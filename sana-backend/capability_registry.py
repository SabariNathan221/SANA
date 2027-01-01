
from dataclasses import dataclass

from device_tools import (
    READ_ONLY_DECLARATIONS,
    APPLICATION_DECLARATIONS,
    CONTROL_DECLARATIONS,
    ACTIVE_ACTIONS,
    is_action_allowed
)


@dataclass(frozen=True)
class Capability:
    name: str
    category: str
    verification_field: str | None
    requires_user_input: bool


class CapabilityRegistry:

    def __init__(self):

        self._capabilities = {}

        verification_fields = {
            "open_app": "launch_verified",
            "close_app": "outcome_verified",
            "play_media": "outcome_verified"
        }

        groups = (
            ("read_only", READ_ONLY_DECLARATIONS),
            ("application", APPLICATION_DECLARATIONS),
            ("device_control", CONTROL_DECLARATIONS)
        )

        for category, declarations in groups:

            for declaration in declarations:

                name = declaration.name

                self._capabilities[name] = Capability(
                    name=name,
                    category=category,
                    verification_field=verification_fields.get(name),
                    requires_user_input=category != "read_only"
                )

    def get(self, name):

        return self._capabilities.get(name)

    def available(self):

        return [
            capability
            for capability in self._capabilities.values()
            if capability.name in ACTIVE_ACTIONS
            and is_action_allowed(
                capability.name,
                owner_verified=False,
                allow_app_launch=True
            )
        ]

    def authorized(self, name):

        return any(
            capability.name == name
            for capability in self.available()
        )


class CapabilityExecutor:

    def __init__(self, bridge, registry):

        self.bridge = bridge
        self.registry = registry

    @staticmethod
    def failure(message):

        return {
            "success": False,
            "message": message,
            "execution_status": "failed",
            "outcome_verified": False
        }

    async def execute(
        self,
        action,
        arguments,
        user_input_seen
    ):

        capability = self.registry.get(action)

        if capability is None:
            return self.failure("Capability unavailable")

        if not self.registry.authorized(action):
            return self.failure("Capability not authorized")

        if (
            capability.requires_user_input
            and not user_input_seen
        ):
            return self.failure("User input not established")

        result = await self.bridge.execute(
            action,
            arguments
        )

        return self.evaluate(capability, result)

    def evaluate(self, capability, result):

        if not isinstance(result, dict):
            return self.failure("Invalid execution result")

        response = dict(result)

        if result.get("success") is not True:

            response["execution_status"] = "failed"
            response["outcome_verified"] = False

            return response

        if capability.category == "read_only":

            response["execution_status"] = "completed"

            return response

        field = capability.verification_field

        verified = (
            field is not None
            and result.get(field) is True
        )

        response["outcome_verified"] = verified

        if verified:

            response["execution_status"] = "verified"

        else:

            response["success"] = False

            response["execution_status"] = (
                "dispatched_unverified"
            )

            response["message"] = (
                "Action was requested, but the requested "
                "outcome could not be verified."
            )

        return response
