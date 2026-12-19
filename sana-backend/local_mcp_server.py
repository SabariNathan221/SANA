from datetime import datetime
from mcp.server.fastmcp import FastMCP

mcp = FastMCP("SANA Local Tools")

@mcp.tool()
def get_local_datetime() -> dict:
    """Get the backend computer's current local date and time."""

    now = datetime.now().astimezone()

    return {
        "date": now.strftime("%Y-%m-%d"),
        "time": now.strftime("%H:%M:%S"),
        "timezone": str(now.tzinfo)
    }

if __name__ == "__main__":
    mcp.run(transport="stdio")