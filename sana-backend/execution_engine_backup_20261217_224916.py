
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

            goal = self.create_fallback_goal(
                action,
                arguments,
                direct
            )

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
