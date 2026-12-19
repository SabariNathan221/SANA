
import asyncio

from agent_planner import execute_adaptive_task


class IntelligentExecutionEngine:

    def __init__(
        self,
        executor,
        bridge,
        client,
        model
    ):

        self.executor = executor
        self.bridge = bridge
        self.client = client
        self.model = model

        self.lock = asyncio.Lock()

    async def execute(
        self,
        action,
        arguments,
        user_input_seen
    ):

        async with self.lock:

            if not user_input_seen:

                return {
                    "success": False,
                    "message": "User input not established",
                    "outcome_verified": False
                }

            import re

            requested_app = ""

            if isinstance(arguments, dict):
                requested_app = str(
                    arguments.get("app_name", "")
                ).strip()

            normalized_app = re.sub(
                r"[^a-z0-9]",
                "",
                requested_app.casefold()
            )

            spotify_aliases = {
                "spotify",
                "spotifyapp",
                "spotifymusic",
                "spotifymusicandpodcasts",
                "comspotify music".replace(" ", "")
            }

            if action == "play_media":
                print(
                    "REQUESTED APPLICATION:",
                    repr(requested_app),
                    flush=True
                )

            if (
                action == "play_media"
                and normalized_app in spotify_aliases
            ):
                from spotify_provider import execute_spotify

                if not self.executor.registry.authorized(action):
                    return {
                        "success": False,
                        "message": "Action not authorized",
                        "outcome_verified": False,
                        "execution_status": "failed"
                    }

                print(
                    "SPOTIFY API PROVIDER SELECTED",
                    flush=True
                )

                response = await execute_spotify(
                    arguments.get("query", "")
                )

                print(
                    "SPOTIFY RESULT:",
                    response.get("execution_status"),
                    flush=True
                )

                return response

            if action == "play_media":

                print(
                    "MEDIA ROUTING BLOCKED:",
                    repr(requested_app),
                    flush=True
                )

                return {
                    "success": False,
                    "message": (
                        "No verified playback provider "
                        "for the requested application"
                    ),
                    "execution_status": "unsupported",
                    "outcome_verified": False
                }

            direct = await self.executor.execute(
                action,
                arguments,
                user_input_seen
            )

            status = direct.get(
                "execution_status",
                "failed"
            )

            print(
                "ENGINE DIRECT RESULT:",
                status,
                flush=True
            )

            if status in ("verified", "completed"):
                return direct

            # Do not launch an application as an
            # automatic fallback for a background action.
            goal = None

            if goal is None:
                return direct

            app_name = arguments.get("app_name", "")

            print(
                "ENGINE: ADAPTIVE FALLBACK STARTED",
                flush=True
            )

            try:

                result = await execute_adaptive_task(
                    goal,
                    app_name,
                    self.bridge,
                    self.client,
                    self.model
                )

            except asyncio.CancelledError:
                raise

            except Exception as error:

                print(
                    "ENGINE FALLBACK ERROR:",
                    type(error).__name__,
                    flush=True
                )

                return {
                    "success": False,
                    "message": "Alternative execution failed",
                    "execution_status": "failed",
                    "outcome_verified": False
                }

            verified = (
                result.get("success") is True
                and result.get("outcome_verified") is True
            )

            response = dict(result)

            response["success"] = verified
            response["outcome_verified"] = verified

            response["execution_status"] = (
                "verified"
                if verified
                else "fallback_unverified"
            )

            print(
                "ENGINE FALLBACK RESULT:",
                response["execution_status"],
                flush=True
            )

            return response

    async def execute_mcp(
        self,
        manager,
        arguments,
        user_input_seen
    ):

        import json
        from jsonschema import validate

        async with self.lock:

            def failure(message):
                return {
                    "success": False,
                    "execution_status": "failed",
                    "outcome_verified": False,
                    "message": message
                }

            if not user_input_seen:
                return failure("User input not established")

            if not isinstance(arguments, dict):
                return failure("Invalid arguments")

            if set(arguments) != {
                "tool_id", "arguments_json"
            }:
                return failure("Invalid argument fields")

            tool_id = arguments["tool_id"]
            raw = arguments["arguments_json"]

            if not isinstance(tool_id, str):
                return failure("Invalid tool identifier")

            if not isinstance(raw, str) or len(raw) > 8000:
                return failure("Invalid tool arguments")

            if not manager.authorized(tool_id):
                return failure("MCP tool not authorized")

            try:
                payload = json.loads(raw)

                if not isinstance(payload, dict):
                    return failure("Expected JSON object")

                validate(
                    instance=payload,
                    schema=manager.tools[tool_id]["input_schema"]
                )

            except Exception:
                return failure("Tool schema validation failed")

            result = await manager.execute(
                tool_id,
                payload
            )

            if len(json.dumps(result)) > 20000:
                return failure("MCP response exceeds safe size")

            return result

    @staticmethod
    def create_fallback_goal(
        action,
        arguments,
        direct
    ):

        if not isinstance(arguments, dict):
            return None

        # Never retry arbitrary or sensitive actions.
        # Each fallback requires an explicit safe mapping.

        if action != "play_media":
            return None

        if direct.get("execution_status") != (
            "dispatched_unverified"
        ):
            return None

        app_name = arguments.get("app_name")
        query = arguments.get("query")

        if (
            not isinstance(app_name, str)
            or not app_name.strip()
            or len(app_name) > 100
            or not isinstance(query, str)
            or not query.strip()
            or len(query) > 500
        ):
            return None

        return (
            "Complete the requested media playback in "
            + app_name
            + ". Requested media: "
            + query
            + ". First inspect whether the requested media "
              "is already playing. If it is, do not repeat "
              "the playback action. Otherwise use the "
              "available interface to find and play the "
              "requested media. Searching alone is not "
              "completion. Stop on ambiguity, rejection "
              "or protected screens. Do not make purchases, "
              "change subscriptions or access credentials."
        )
