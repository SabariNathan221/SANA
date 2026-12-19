import asyncio
import json

from pathlib import Path
from contextlib import asynccontextmanager

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

class MCPManager:

    def __init__(self):

        self.config_path = (
            Path(__file__).resolve().parent
            / "mcp_servers.json"
        )

        self.tools = {}
        self.servers = {}
        self.lock = asyncio.Lock()

    def load_config(self):

        if not self.config_path.exists():
            return {}

        config = json.loads(
            self.config_path.read_text(
                encoding="utf-8"
            )
        )

        return config.get("servers", {})

    @asynccontextmanager
    async def connect(self, server):

        parameters = StdioServerParameters(
            command=server["command"],
            args=server.get("args", [])
        )

        async with stdio_client(parameters) as streams:

            reader, writer = streams

            async with ClientSession(
                reader,
                writer
            ) as session:

                await session.initialize()

                yield session

    async def discover_tools(self):

        async with self.lock:

            self.tools.clear()
            self.servers = self.load_config()

            for server_name, server in self.servers.items():

                if server.get("enabled") is not True:
                    continue

                try:

                    async with asyncio.timeout(20):

                        async with self.connect(server) as session:

                            cursor = None
                            pages = 0

                            while True:

                                result = await session.list_tools(
                                    cursor=cursor
                                )

                                for tool in result.tools:

                                    tool_id = (
                                        server_name
                                        + ":"
                                        + tool.name
                                    )

                                    self.tools[tool_id] = {
                                        "server": server_name,
                                        "name": tool.name,
                                        "description": (
                                            tool.description or ""
                                        ),
                                        "input_schema": (
                                            tool.inputSchema
                                        )
                                    }

                                cursor = result.nextCursor
                                pages += 1

                                if not cursor or pages >= 20:
                                    break

                    print(
                        "MCP SERVER DISCOVERED:",
                        server_name,
                        flush=True
                    )

                except Exception as error:

                    print(
                        "MCP DISCOVERY ERROR:",
                        server_name,
                        type(error).__name__,
                        flush=True
                    )

            return self.available_tools()

    def authorized(self, tool_id):

        tool = self.tools.get(tool_id)

        if not tool:
            return False

        server = self.servers.get(
            tool["server"], {}
        )

        return (
            server.get("enabled") is True
            and tool["name"] in server.get(
                "allowed_read_only_tools", []
            )
        )

    def available_tools(self):

        return {
            tool_id: tool
            for tool_id, tool in self.tools.items()
            if self.authorized(tool_id)
        }

    async def execute(self, tool_id, arguments):

        async with self.lock:

            if not self.authorized(tool_id):

                return {
                    "success": False,
                    "execution_status": "denied",
                    "message": "MCP tool not authorized"
                }

            if not isinstance(arguments, dict):

                return {
                    "success": False,
                    "execution_status": "failed",
                    "message": "Invalid tool arguments"
                }

            tool = self.tools[tool_id]

            server = self.servers[
                tool["server"]
            ]

            try:

                async with asyncio.timeout(30):

                    async with self.connect(server) as session:

                        result = await session.call_tool(
                            tool["name"],
                            arguments=arguments
                        )

                if result.isError:

                    return {
                        "success": False,
                        "execution_status": "failed",
                        "message": "MCP tool reported an error"
                    }

                return {
                    "success": True,
                    "execution_status": "completed",
                    "outcome_verified": False,
                    "data": result.model_dump(
                        mode="json"
                    )
                }

            except Exception as error:

                print(
                    "MCP EXECUTION ERROR:",
                    type(error).__name__,
                    flush=True
                )

                return {
                    "success": False,
                    "execution_status": "failed",
                    "message": "MCP execution failed"
                }