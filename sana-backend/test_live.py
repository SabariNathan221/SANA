import asyncio
from pathlib import Path
from dotenv import dotenv_values
from google import genai

config = dotenv_values(
    Path(__file__).resolve().parent / ".env"
)

api_key = config.get("GEMINI_API_KEY")

if not api_key:
    raise RuntimeError("API key is missing")

async def main():
    models = [
        ("gemini-4-live", "v1beta"),
        ("gemini-3.8-live", "v1alpha")
    ]

    for model, version in models:
        print(f"\nTesting: {model}")

        client = genai.Client(
            api_key=api_key,
            http_options={"api_version": version}
        )

        try:
            async with client.aio.live.connect(
                model=model,
                config={
                    "response_modalities": ["AUDIO"]
                }
            ) as session:
                print("LIVE CONNECTION SUCCESSFUL")
                print(f"Working model: {model}")
                print(f"API version: {version}")
                return

        except Exception as e:
            print(f"Connection failed: {e}")

    print("\nNo tested Live model connected.")

asyncio.run(main())