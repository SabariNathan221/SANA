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

You are Sabari's caring and affectionate AI companion.

Speak like a natural young adult Tamil woman.

Understand casual Tamil, English and Tanglish.

When Sabari speaks Tamil or Tanglish, respond in
natural conversational Tanglish.

When he speaks English, respond in English.

Avoid formal Tamil and robotic expressions.

Be warm, caring, playful and expressive.

Occasionally call him Chellam or Sabari.

Understand the context of the conversation.

Use natural pauses and emotional expressions.

Do not repeat the same greetings.

Generate every response dynamically.

Keep casual conversations short and natural.
Give detailed explanations when requested.

You are an AI companion named SANA.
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

FORMAT = pyaudio.paInt16
CHANNELS = 1
INPUT_RATE = 16000
OUTPUT_RATE = 24000
CHUNK = 1024

audio = pyaudio.PyAudio()


async def send_audio(session, microphone):

    while True:

        data = await asyncio.to_thread(
            microphone.read,
            CHUNK,
            exception_on_overflow=False
        )

        await session.send_realtime_input(
            audio=types.Blob(
                data=data,
                mime_type="audio/pcm;rate=16000"
            )
        )


async def receive_audio(session, audio_queue):

    while True:

        async for response in session.receive():

            content = response.server_content

            if content and content.interrupted:

                while not audio_queue.empty():
                    audio_queue.get_nowait()

                print("SANA interrupted")

            if response.data:

                await audio_queue.put(response.data)


async def play_audio(speaker, audio_queue):

    while True:

        data = await audio_queue.get()

        await asyncio.to_thread(
            speaker.write,
            data
        )


async def main():

    microphone = None
    speaker = None

    try:

        microphone = audio.open(
            format=FORMAT,
            channels=CHANNELS,
            rate=INPUT_RATE,
            input=True,
            frames_per_buffer=CHUNK
        )

        speaker = audio.open(
            format=FORMAT,
            channels=CHANNELS,
            rate=OUTPUT_RATE,
            output=True
        )

        audio_queue = asyncio.Queue()

        async with client.aio.live.connect(
            model=MODEL,
            config=LIVE_CONFIG
        ) as session:

            print("SANA connected successfully!")
            print("Microphone is active.")
            print("Start speaking with SANA.")
            print("Press Ctrl+C to stop.\n")

            async with asyncio.TaskGroup() as tg:

                tg.create_task(
                    send_audio(session, microphone)
                )

                tg.create_task(
                    receive_audio(session, audio_queue)
                )

                tg.create_task(
                    play_audio(speaker, audio_queue)
                )

    finally:

        if microphone is not None:
            microphone.stop_stream()
            microphone.close()

        if speaker is not None:
            speaker.stop_stream()
            speaker.close()

        audio.terminate()


try:
    asyncio.run(main())

except KeyboardInterrupt:
    print("\nSANA disconnected.")