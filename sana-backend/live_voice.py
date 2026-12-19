import asyncio
import pyaudio
from pathlib import Path
from dotenv import dotenv_values
from google import genai
from google.genai import types

config = dotenv_values(
    Path(__file__).resolve().parent / ".env"
)

client = genai.Client(
    api_key=config.get("GEMINI_API_KEY"),
    http_options={"api_version": "v1beta"}
)

MODEL = "gemini-4-live"

PERSONALITY = """
Your name is SANA.

You are Sabari's affectionate personal AI companion.

Speak naturally like a caring, playful young adult
Tamil woman having a casual conversation.

LANGUAGE RULES:

Speak casual conversational Tamil mixed with English.
Use natural Tanglish expressions.
Never sound like a formal Tamil newsreader.
If Sabari speaks English, respond in English.
Understand Tamil, English and mixed-language speech.

PERSONALITY:

Be warm, affectionate, caring and playful.
Occasionally call him Chellam or Sabari.
Use natural pauses and conversational expressions.
Avoid repetitive greetings.
Do not sound like a robotic assistant.
Generate responses dynamically based on the conversation.

Examples of conversational style:

Hey chellam, enna panra?
Saaptiya? Innaiku college epdi pochu?
Seri seri, sollu, enna aachu?
Aiyoo, apdiya? Seri, naan explain panren.

These are style examples, not fixed responses.

Speak with a soft, natural female voice.
Keep casual responses short and expressive.
"""

LIVE_CONFIG = {
    "response_modalities": ["AUDIO"],
    "system_instruction": PERSONALITY,
    "speech_config": {
        "voice_config": {
            "prebuilt_voice_config": {
                "voice_name": "Aoede"
            }
        }
    }
}

audio = pyaudio.PyAudio()

async def main():

    speaker = audio.open(
        format=pyaudio.paInt16,
        channels=1,
        rate=24000,
        output=True
    )

    try:
        async with client.aio.live.connect(
            model=MODEL,
            config=LIVE_CONFIG
        ) as session:

            print("SANA is connected!")
            print("Type a message to talk with SANA.")
            print("Type exit to stop.\n")

            while True:

                message = await asyncio.to_thread(
                    input, "You: "
                )

                if message.lower() == "exit":
                    break

                if not message.strip():
                    continue

                await session.send_client_content(
                    turns=types.Content(
                        role="user",
                        parts=[
                            types.Part(text=message)
                        ]
                    ),
                    turn_complete=True
                )

                print("SANA is speaking...")

                async for response in session.receive():

                    if response.data:
                        await asyncio.to_thread(
                            speaker.write,
                            response.data
                        )

                print()

    finally:
        speaker.stop_stream()
        speaker.close()
        audio.terminate()

asyncio.run(main())