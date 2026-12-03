"""Strategy catalogue route; executable strategies remain owned by the registry."""
from fastapi import APIRouter

from rovexquant.strategies.catalogue import strategy_catalogue_payload
from rovexquant.strategies.registry import default_registry

router = APIRouter()


@router.get("/api/v1/strategies")
def strategies():
    """Return the complete catalogue with honest execution/validation state."""
    executable = {item.metadata.strategy_id: item for item in default_registry().all()}
    payload = strategy_catalogue_payload()
    for item in payload:
        implementation = executable.get(item["strategy_id"])
        if implementation is not None:
            item["version"] = implementation.metadata.version
            item["description"] = implementation.metadata.description
        else:
            item["version"] = "catalogue-1.0"
            item["description"] = item["use_case"]
    return payload
