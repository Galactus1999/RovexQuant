package com.rovexquant.app.feature.workspace

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rovexquant.app.data.local.QuantSessionStore
import com.rovexquant.app.data.model.MarketIndexInstrument
import com.rovexquant.app.data.model.EodMarketSnapshot
import com.rovexquant.app.data.model.MarketEquityInstrument
import com.rovexquant.app.data.model.MarketTick
import com.rovexquant.app.data.model.MarketIngestionStatus
import com.rovexquant.app.data.model.QuantSession
import com.rovexquant.app.data.remote.mergeLatestMarketTicks
import com.rovexquant.app.data.repository.MarketStream
import com.rovexquant.app.data.repository.QuantDataRepository
import com.rovexquant.app.data.repository.QuantRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

data class QuantWorkspaceUiState(
    val restoringSession: Boolean = true,
    val session: QuantSession? = null,
    val savedConnection: QuantSessionStore.SavedConnection = QuantSessionStore.SavedConnection("", ""),
    val loginLoading: Boolean = false,
    val loginError: String? = null,
    val ticks: Map<String, MarketTick> = emptyMap(),
    val indexKeys: Map<String, String> = emptyMap(),
    val equities: List<MarketEquityInstrument> = emptyList(),
    val streamStatus: String = "Not connected",
    val eodSnapshot: EodMarketSnapshot? = null,
    val eodSnapshotStatus: String = "EOD snapshot not loaded",
    val marketIngestionStatus: MarketIngestionStatus? = null,
    val marketIngestionStatusLabel: String = "Persistent database status not checked",
    val marketSubscriptionMode: String = "ltpc",
    val fullFeedInstrumentKeys: Set<String> = emptySet()
)

internal const val UPSTOX_FULL_FEED_MAX_KEYS = 2_000

internal fun maxFullFeedEquityCount(indexBenchmarkCount: Int): Int =
    (UPSTOX_FULL_FEED_MAX_KEYS - indexBenchmarkCount.coerceAtLeast(0)).coerceAtLeast(0)

internal fun buildMarketSubscriptions(
    mode: String,
    resolvedIndices: Map<String, String>,
    equities: List<MarketEquityInstrument>,
    fullFeedInstrumentKeys: Set<String>
): List<String> {
    val indexKeys = resolvedIndices.values.distinct()
    val selectedKeys = if (mode == "full") {
        fullFeedInstrumentKeys.filter { it.startsWith("NSE_EQ|") }
    } else {
        equities.map { it.instrumentKey }
    }
    return (indexKeys + selectedKeys).distinct()
}
/** Owns session, stream lifecycle and workspace state across Compose recompositions. */
class QuantWorkspaceViewModel(
    application: Application,
    val repository: QuantDataRepository
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, QuantRepository(application))

    private val _uiState = MutableStateFlow(QuantWorkspaceUiState())
    val uiState = _uiState.asStateFlow()
    private var marketStream: MarketStream? = null
    private var marketJob: Job? = null
    private var loginJob: Job? = null
    private var eodSnapshotJob: Job? = null
    private var ingestionStatusJob: Job? = null
    private val authMutex = Mutex()

    init {
        restoreSession()
    }

    fun login(baseUrl: String, username: String, password: String) {
        if (_uiState.value.loginLoading) return
        loginJob = viewModelScope.launch {
            _uiState.update { it.copy(loginLoading = true, loginError = null) }
            try {
                authMutex.withLock {
                    val session = repository.login(baseUrl, username, password)
                    repository.saveSession(session, username)
                    _uiState.update {
                        it.copy(
                            session = session,
                            savedConnection = QuantSessionStore.SavedConnection(session.baseUrl, username.trim()),
                            loginError = null
                        )
                    }
                    startMarketStream(session)
                    refreshEodSnapshot(session)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update {
                    it.copy(loginError = failure.message ?: "Unable to sign in securely.")
                }
            } finally {
                _uiState.update { it.copy(loginLoading = false) }
            }
        }
    }

    fun signOut() {
        loginJob?.cancel()
        loginJob = null
        eodSnapshotJob?.cancel()
        eodSnapshotJob = null
        ingestionStatusJob?.cancel()
        ingestionStatusJob = null
        stopMarketStream()
        viewModelScope.launch { authMutex.withLock { repository.clearSession() } }
        _uiState.update {
            it.copy(
                session = null,
                ticks = emptyMap(),
                indexKeys = emptyMap(),
                equities = emptyList(),
                streamStatus = "Not connected",
                eodSnapshot = null,
                eodSnapshotStatus = "EOD snapshot not loaded",
                marketIngestionStatus = null,
                marketIngestionStatusLabel = "Persistent database status not checked",
                loginError = null
            )
        }
    }

    private fun restoreSession() {
        viewModelScope.launch {
            var savedConnection = QuantSessionStore.SavedConnection("", "")
            try {
                savedConnection = repository.loadSavedConnection()
                val stored = repository.loadSession()
                if (stored != null) {
                    try {
                        if (repository.validateSession(stored)) {
                            _uiState.update { it.copy(session = stored) }
                            startMarketStream(stored)
                            refreshEodSnapshot(stored)
                        } else {
                            repository.clearSession()
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Preserve the encrypted token during temporary network/server failures.
                        // The user can retry login; the next launch will validate it again.
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A local keystore/storage failure must not crash the workspace.
            } finally {
                _uiState.update {
                    it.copy(restoringSession = false, savedConnection = savedConnection)
                }
            }
        }
    }

    fun setMarketSubscriptionMode(mode: String) {
        if (mode !in setOf("ltpc", "full")) return
        if (_uiState.value.marketSubscriptionMode == mode) return
        _uiState.update { it.copy(marketSubscriptionMode = mode) }
        _uiState.value.session?.let(::startMarketStream)
    }

    fun toggleFullFeedInstrument(instrumentKey: String) {
        if (!instrumentKey.startsWith("NSE_EQ|")) return
        val current = _uiState.value
        val maximumEquities = maxFullFeedEquityCount(current.indexKeys.values.distinct().size)
        if (instrumentKey !in current.fullFeedInstrumentKeys &&
            current.fullFeedInstrumentKeys.size >= maximumEquities
        ) {
            _uiState.update {
                it.copy(streamStatus = "Full Feed watchlist limit reached · $maximumEquities equities plus ${current.indexKeys.values.distinct().size} NSE index benchmarks (2,000 total)")
            }
            return
        }
        _uiState.update { state ->
            val updated = state.fullFeedInstrumentKeys.toMutableSet()
            if (!updated.add(instrumentKey)) updated.remove(instrumentKey)
            state.copy(fullFeedInstrumentKeys = updated)
        }
        if (_uiState.value.marketSubscriptionMode == "full") {
            _uiState.value.session?.let(::startMarketStream)
        }
    }

    fun reconnectMarketStream() {
        val session = _uiState.value.session ?: return
        startMarketStream(session)
    }

    fun refreshEodSnapshot() {
        val session = _uiState.value.session ?: return
        refreshEodSnapshot(session, force = true)
    }

    fun refreshMarketIngestionStatus() {
        val session = _uiState.value.session ?: return
        refreshMarketIngestionStatus(session)
    }

    private fun refreshMarketIngestionStatus(session: QuantSession) {
        ingestionStatusJob?.cancel()
        _uiState.update {
            it.copy(marketIngestionStatusLabel = "Checking PostgreSQL ingestion status…")
        }
        ingestionStatusJob = viewModelScope.launch {
            try {
                val status = repository.fetchMarketIngestionStatus(session, "nse")
                val label = when (status.status) {
                    "SUCCEEDED" -> "Latest collection completed"
                    "FAILED" -> "Latest collection failed"
                    "RUNNING" -> "Collection currently running"
                    "EMPTY" -> "Collection returned no usable rows"
                    "NOT_RUN" -> "No collection recorded yet"
                    else -> "Ingestion status: ${status.status}"
                }
                _uiState.update {
                    it.copy(marketIngestionStatus = status, marketIngestionStatusLabel = label)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update {
                    it.copy(
                        marketIngestionStatusLabel = failure.message
                            ?: "Persistent ingestion status unavailable"
                    )
                }
            }
        }
    }

    private fun refreshEodSnapshot(session: QuantSession, force: Boolean = false) {
        eodSnapshotJob?.cancel()
        _uiState.update {
            it.copy(
                eodSnapshotStatus = "Requesting latest NSE EOD collection…",
                marketIngestionStatusLabel = "Checking persistent collection state…"
            )
        }
        eodSnapshotJob = viewModelScope.launch {
            try {
                val requestStatus = repository.requestMarketIngestion(session, "nse", force)
                _uiState.update {
                    it.copy(
                        eodSnapshotStatus = if (requestStatus == "QUEUED" || requestStatus == "RUNNING") {
                            "NSE EOD collection queued · waiting for persisted data…"
                        } else {
                            "Checking the latest persisted NSE snapshot…"
                        }
                    )
                }

                var ingestion = repository.fetchMarketIngestionStatus(session, "nse")
                fun publishStatus(status: MarketIngestionStatus) {
                    val label = when (status.status) {
                        "SUCCEEDED" -> "Latest collection completed"
                        "FAILED" -> "Latest collection failed"
                        "RUNNING" -> "Collection currently running"
                        "EMPTY" -> "Collection returned no usable rows"
                        "NOT_RUN" -> "No collection recorded yet"
                        else -> "Ingestion status: ${status.status}"
                    }
                    _uiState.update {
                        it.copy(marketIngestionStatus = status, marketIngestionStatusLabel = label)
                    }
                }
                publishStatus(ingestion)

                if (ingestion.status == "RUNNING") {
                    for (attempt in 0 until 48) {
                        delay(5_000)
                        ingestion = repository.fetchMarketIngestionStatus(session, "nse")
                        publishStatus(ingestion)
                        if (ingestion.status != "RUNNING") break
                    }
                    if (ingestion.status == "RUNNING") {
                        _uiState.update {
                            it.copy(eodSnapshotStatus = "Collection is still running · retaining the last successful snapshot")
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update {
                    it.copy(
                        marketIngestionStatusLabel = failure.message
                            ?: "Automatic market collection could not be started; checking cached data"
                    )
                }
            }

            // Always attempt the read after collection. The backend serves the last
            // successful batch, so a failed refresh never replaces good cached data.
            try {
                val snapshot = repository.fetchLatestEodMarketSnapshot(session, "nse")
                _uiState.update {
                    it.copy(
                        eodSnapshot = snapshot,
                        eodSnapshotStatus = "EOD snapshot ready · ${snapshot.tradingDate}"
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update {
                    it.copy(
                        eodSnapshotStatus = failure.message
                            ?: "Latest NSE EOD snapshot unavailable; the previous successful snapshot is retained"
                    )
                }
            }
        }
    }

    private fun startMarketStream(session: QuantSession) {
        stopMarketStream()
        val controller = repository.createMarketStream(
            session = session,
            onStatus = { status -> _uiState.update { it.copy(streamStatus = status) } },
            onTicks = { ticks ->
                _uiState.update { current ->
                    val merged = current.ticks.toMutableMap()
                    mergeLatestMarketTicks(merged, ticks)
                    current.copy(ticks = merged)
                }
            },
            subscriptionMode = _uiState.value.marketSubscriptionMode
        )
        marketStream = controller
        _uiState.update { it.copy(streamStatus = "Loading official NSE index and equity masters") }

        marketJob = viewModelScope.launch {
            try {
                val cachedIndices = try {
                    repository.loadCachedIndexInstruments()?.instruments.orEmpty()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                val cachedEquities = try {
                    repository.loadCachedEquityInstruments()?.instruments.orEmpty()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                val cachedResolvedIndices = resolveDashboardIndices(cachedIndices)
                if (cachedResolvedIndices.isNotEmpty() || cachedEquities.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            indexKeys = cachedResolvedIndices,
                            equities = cachedEquities,
                            streamStatus = "Loaded on-device NSE instrument library · refreshing master"
                        )
                    }
                }

                suspend fun persistMaster(block: suspend () -> Unit) {
                    try {
                        block()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Cache write failure must not block market data or company search.
                    }
                }

                var indexMasterFailure: String? = null
                val indexMaster = try {
                    val fresh = repository.fetchIndexInstruments(session)
                    val merged = (fresh + cachedIndices).distinctBy { it.instrumentKey }
                    require(merged.isNotEmpty()) { "NSE index master returned no instruments." }
                    persistMaster { repository.saveCachedIndexInstruments(merged) }
                    merged
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    indexMasterFailure = failure.message ?: "NSE index master unavailable"
                    cachedIndices
                }
                val resolvedIndices = resolveDashboardIndices(indexMaster)

                var equityMasterFailure: String? = null
                val equities = try {
                    val fresh = repository.fetchEquityInstruments(session)
                    if (fresh.isEmpty()) throw IllegalStateException("NSE equity master returned no instruments.")
                    persistMaster { repository.saveCachedEquityInstruments(fresh) }
                    fresh
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    equityMasterFailure = failure.message ?: "NSE equity master unavailable"
                    cachedEquities
                }

                if (resolvedIndices.isEmpty() && equities.isEmpty()) {
                    throw IllegalStateException(
                        "No usable NSE instrument master is available. Index: ${indexMasterFailure ?: "no benchmark matches"}; equities: ${equityMasterFailure ?: "no cached instruments"}."
                    )
                }

                val subscriptionMode = _uiState.value.marketSubscriptionMode
                val selectedEquities = _uiState.value.fullFeedInstrumentKeys
                // Keep every mapped sector/index benchmark subscribed in both modes.
                // Full Feed adds depth for selected equities without silently dropping
                // sector-index quotes from the heatmap.
                val subscriptions = buildMarketSubscriptions(
                    mode = subscriptionMode,
                    resolvedIndices = resolvedIndices,
                    equities = equities,
                    fullFeedInstrumentKeys = selectedEquities
                )
                val maximumKeys = if (subscriptionMode == "full") UPSTOX_FULL_FEED_MAX_KEYS else 5_000
                if (subscriptions.size > maximumKeys) {
                    throw IllegalStateException(
                        "NSE $subscriptionMode selection (${subscriptions.size}) exceeds Upstox's $maximumKeys instrument limit."
                    )
                }
                if (subscriptions.isEmpty()) {
                    throw IllegalStateException(
                        if (subscriptionMode == "full") "No verified NSE index or selected equity instruments are available for Full Feed."
                        else "No verified NSE instruments are available for LTPC streaming."
                    )
                }
                _uiState.update {
                    it.copy(
                        indexKeys = resolvedIndices,
                        equities = equities,
                        streamStatus = when {
                            subscriptionMode == "full" ->
                                "Full Feed · ${resolvedIndices.size} index benchmarks + ${selectedEquities.size} selected equities · depth and extended fields"
                            resolvedIndices.isEmpty() ->
                                "Equities-only feed · index master unavailable: ${indexMasterFailure ?: "no benchmark matches"}"
                            equities.isEmpty() ->
                                "Indices-only feed · equity master unavailable: ${equityMasterFailure ?: "no cached instruments"}"
                            indexMasterFailure != null && equityMasterFailure != null ->
                                "Degraded · using cached instrument masters"
                            indexMasterFailure != null ->
                                "Using cached index master · refresh failed: $indexMasterFailure"
                            equityMasterFailure != null ->
                                "Using cached NSE company library · refresh failed: $equityMasterFailure"
                            else -> "Connecting · ${equities.size} equities + ${resolvedIndices.size} indices"
                        }
                    )
                }
                controller.start(subscriptions)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update {
                    it.copy(streamStatus = failure.message ?: "Unable to load official or cached NSE instrument master")
                }
            }
        }
    }

    private fun resolveDashboardIndices(master: List<MarketIndexInstrument>): Map<String, String> {
        val aliases = mapOf(
            "NIFTY 50" to listOf("NIFTY 50"),
            "NIFTY BANK" to listOf("NIFTY BANK"),
            "NIFTY FINANCIAL SERVICES" to listOf("NIFTY FINANCIAL SERVICES", "NIFTY FIN SERVICE"),
            "NIFTY IT" to listOf("NIFTY IT"),
            "NIFTY AUTO" to listOf("NIFTY AUTO"),
            "NIFTY PHARMA" to listOf("NIFTY PHARMA"),
            "NIFTY HEALTHCARE" to listOf("NIFTY HEALTHCARE"),
            "NIFTY FMCG" to listOf("NIFTY FMCG"),
            "NIFTY METAL" to listOf("NIFTY METAL"),
            "NIFTY OIL & GAS" to listOf("NIFTY OIL & GAS", "NIFTY OIL AND GAS"),
            "NIFTY REALTY" to listOf("NIFTY REALTY"),
            "NIFTY POWER" to listOf("NIFTY POWER"),
            "NIFTY MEDIA" to listOf("NIFTY MEDIA"),
            "NIFTY PSU BANK" to listOf("NIFTY PSU BANK"),
            "NIFTY PRIVATE BANK" to listOf("NIFTY PRIVATE BANK"),
            "NIFTY CONSUMER DURABLES" to listOf("NIFTY CONSUMER DURABLES"),
            "NIFTY CAPITAL GOODS" to listOf("NIFTY CAPITAL GOODS"),
            "NIFTY CHEMICALS" to listOf("NIFTY CHEMICALS"),
            "NIFTY CEMENT" to listOf("NIFTY CEMENT"),
            "NIFTY TELECOMMUNICATIONS" to listOf("NIFTY TELECOMMUNICATIONS", "NIFTY TELECOM")
        )
        fun normalize(value: String) = value.uppercase().filter { it.isLetterOrDigit() }

        return buildMap {
            aliases.forEach { (dashboardName, names) ->
                val candidates = names.map(::normalize).toSet()
                val match = master.firstOrNull { instrument ->
                    normalize(instrument.name) in candidates ||
                        normalize(instrument.tradingSymbol) in candidates
                }
                if (match != null) put(dashboardName, match.instrumentKey)
            }
        }
    }

    private fun stopMarketStream() {
        marketJob?.cancel()
        marketJob = null
        marketStream?.stop()
        marketStream = null
    }

    override fun onCleared() {
        stopMarketStream()
        super.onCleared()
    }
}
