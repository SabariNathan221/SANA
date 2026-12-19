
import asyncio
from pathlib import Path

from dotenv import dotenv_values
from google import genai
from google.genai import types

config = dotenv_values(
    Path(__file__).resolve().parent / ".env"
)

client = genai.Client(
    api_key=config["GEMINI_API_KEY"],
    http_options={"api_version": "v1beta"}
)

MODEL = "gemini-4-live"

battery_function = types.FunctionDeclaration(
    name="get_battery",
    description="Get the current phone battery percentage",
    parameters={
        "type": "OBJECT",
        "properties": {}
    }
)

live_config = {
    "response_modalities": ["AUDIO"],

    "system_instruction": (
        "You are SANA, a mobile assistant. "
        "When asked about battery percentage, "
        "always call the get_battery function. "
        "Never guess the battery percentage."
    ),

    "tools": [
        types.Tool(
            function_declarations=[
                battery_function
            ]
        )
    ]
}


async def test_function_calling():

    print("Connecting to Gemini Live...")

    async with client.aio.live.connect(
        model=MODEL,
        config=live_config
    ) as session:

        print("Gemini Live connected")

        await session.send_client_content(
            turns=types.Content(
                role="user",
                parts=[
                    types.Part(
                        text="What is my phone battery percentage?"
                    )
                ]
            ),
            turn_complete=True
        )

        print("Test instruction sent")

        function_called = False

        async for response in session.receive():

            if response.tool_call:

                for call in response.tool_call.function_calls:

                    print("Function detected:", call.name)
                    print("Arguments:", call.args)

                    if call.name != "get_battery":
                        raise RuntimeError(
                            "Unexpected function"
                        )

                    function_called = True

                    await session.send_tool_response(
                        function_responses=[
                            types.FunctionResponse(
                                id=call.id,
                                name=call.name,
                                response={
                                    "success": True,
                                    "battery_percentage": 75,
                                    "simulated": True
                                }
                            )
                        ]
                    )

                    print("Simulated function result sent")

        if function_called:
            print("FUNCTION CALLING TEST PASSED")
        else:
            print("FUNCTION CALLING TEST FAILED")


async def main():

    try:
        await asyncio.wait_for(
            test_function_calling(),
            timeout=45
        )

    except Exception as e:
        print("TEST ERROR:", repr(e))


asyncio.run(main())
