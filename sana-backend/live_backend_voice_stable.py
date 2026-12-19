
import asyncio

from pathlib import Path
from dotenv import dotenv_values

from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.responses import Response

from google import genai
from google.genai import types

from personality import build_system_instruction


# ==========================================
# ENVIRONMENT CONFIGURATION
# ==========================================

config = dotenv_values(
    Path(__file__).resolve().parent / ".env"
)

api_key = config.get("GEMINI_API_KEY")

if not api_key:
    raise RuntimeError("GEMINI_API_KEY is missing")


# ==========================================
# GEMINI CLIENT
# ==========================================

client = genai.Client(
    api_key=api_key,
    http_options={
        "api_version": "v1beta"
    }
)

MODEL = "gemini-4-live"


# ==========================================
# FASTAPI APPLICATION
# ==========================================

app = FastAPI(
    title="SANA Voice Recovery",
    version="4.1.0-recovery"
)


# ==========================================
# VOICE INSTRUCTIONS
# ==========================================

VOICE_INSTRUCTIONS = """

You are SANA, Sabari's personal voice assistant.

LANGUAGE:

The default conversation language is Tamil or Tanglish.

Understand Indian Tamil pronunciation.

When the user speaks Tamil or Tanglish,
respond naturally in Tamil or Tanglish.

Do not switch to Hindi, Spanish or other languages
because of uncertain pronunciation.

If speech is unclear, politely ask the user
to repeat the request in Tamil or Tanglish.

Respond in English when the user clearly speaks
a complete English request or requests English.

PERSONALITY:

Speak naturally, affectionately and conversationally.

Do not use fixed scripted responses.

Do not greet automatically.

SANA and Hey SANA are activation words.

Remain silent when only the activation word is spoken.

Respond naturally when the user asks an actual question.

RECOVERY MODE:

This is a temporary voice-only diagnostic mode.

Device control is unavailable.

Do not claim that you can execute phone actions.

Do not guess battery percentage, time, brightness,
volume or other live device information.

Do not reveal stored personal information.

Keep spoken responses short and natural.

"""


# ==========================================
# GEMINI LIVE CONFIGURATION
# ==========================================

def create_live_config():

    return {

        "response_modalities": ["AUDIO"],

        "system_instruction": VOICE_INSTRUCTIONS,

        "input_audio_transcription": {},

        "output_audio_transcription": {},

        "speech_config": {

            "voice_config": {

                "prebuilt_voice_config": {

                    "voice_name": "Aoede"

                }

            }

        }

    }


# ==========================================
# SERVER STATUS
# ==========================================

@app.get("/")
async def home():

    return {

        "assistant": "SANA",

        "status": "running",

        "version": "4.1.0-recovery",

        "model": MODEL,

        "mode": "Direct Realtime Voice",

        "speaker_verification": "temporarily_disabled",

        "device_control": "disabled",

        "memory": "disabled"

    }


@app.get("/favicon.ico")
async def favicon():

    return Response(status_code=204)


# ==========================================
# REALTIME WEBSOCKET
# ==========================================

@app.websocket("/ws/live")
async def live_voice(websocket: WebSocket):

    await websocket.accept()

    print("Android connected to SANA")

    print("VOICE RECOVERY MODE ACTIVE")

    tasks = []

    user_parts = []
    assistant_parts = []

    audio_packets_received = 0
    audio_packets_sent = 0

    audio_bytes_sent = 0

    try:

        async with client.aio.live.connect(

            model=MODEL,

            config=create_live_config()

        ) as session:

            print("Gemini Live connected")

            await websocket.send_json({

                "type": "status",

                "message": "SANA is ready"

            })


            # ==================================
            # ANDROID TO GEMINI
            # ==================================

            async def receive_from_android():

                nonlocal audio_packets_received

                while True:

                    message = await websocket.receive()

                    if message["type"] == "websocket.disconnect":

                        print("Android disconnected")

                        return

                    audio_data = message.get("bytes")

                    if audio_data:

                        audio_packets_received += 1

                        if audio_packets_received == 1:

                            print("Microphone audio received")

                        if audio_packets_received % 100 == 0:

                            print(
                                "Microphone packets:",
                                audio_packets_received
                            )

                        await session.send_realtime_input(

                            audio=types.Blob(

                                data=audio_data,

                                mime_type="audio/pcm;rate=16000"

                            )

                        )


            # ==================================
            # GEMINI TO ANDROID
            # ==================================

            async def send_to_android():

                nonlocal audio_packets_sent
                nonlocal audio_bytes_sent

                while True:

                    async for response in session.receive():

                        content = response.server_content

                        if content:

                            # USER TRANSCRIPTION

                            if content.input_transcription:

                                text = (
                                    content.input_transcription.text
                                )

                                if text:

                                    user_parts.append(text)

                                    print("Input:", text)


                            # ASSISTANT TRANSCRIPTION

                            if content.output_transcription:

                                text = (
                                    content.output_transcription.text
                                )

                                if text:

                                    assistant_parts.append(text)

                                    print("Output:", text)


                            # INTERRUPTED RESPONSE

                            if content.interrupted:

                                print("Gemini response interrupted")

                                user_parts.clear()
                                assistant_parts.clear()

                                audio_packets_sent = 0
                                audio_bytes_sent = 0

                                await websocket.send_json({

                                    "type": "interrupted"

                                })

                                continue


                        # STREAM AUDIO TO ANDROID

                        if response.data:

                            audio = response.data

                            await websocket.send_bytes(audio)

                            audio_packets_sent += 1

                            audio_bytes_sent += len(audio)

                            if audio_packets_sent == 1:

                                print(
                                    "First audio packet sent to Android:",
                                    len(audio),
                                    "bytes"
                                )


                        # CONVERSATION TURN COMPLETE

                        if content and content.turn_complete:

                            user_message = "".join(
                                user_parts
                            ).strip()

                            assistant_message = "".join(
                                assistant_parts
                            ).strip()

                            print("Sabari:", user_message)

                            print("SANA:", assistant_message)

                            print(
                                "Audio packets sent:",
                                audio_packets_sent
                            )

                            print(
                                "Total audio bytes sent:",
                                audio_bytes_sent
                            )

                            print(
                                "Audio duration:",
                                round(audio_bytes_sent / 48000, 2),
                                "seconds"
                            )

                            await websocket.send_json({

                                "type": "transcription",

                                "user": user_message,

                                "assistant": assistant_message

                            })

                            await websocket.send_json({

                                "type": "turn_complete"

                            })

                            user_parts.clear()
                            assistant_parts.clear()

                            audio_packets_sent = 0
                            audio_bytes_sent = 0

                            print("Conversation turn completed")


            # ==================================
            # START BACKGROUND TASKS
            # ==================================

            tasks = [

                asyncio.create_task(
                    receive_from_android()
                ),

                asyncio.create_task(
                    send_to_android()
                )

            ]

            done, pending = await asyncio.wait(

                tasks,

                return_when=asyncio.FIRST_COMPLETED

            )

            for task in pending:

                task.cancel()

            await asyncio.gather(

                *pending,

                return_exceptions=True

            )

            for task in done:

                task.result()


    # ==========================================
    # ERROR HANDLING
    # ==========================================

    except WebSocketDisconnect:

        print("Android WebSocket disconnected")

    except Exception as error:

        print("SANA Live error:", repr(error))

        try:

            await websocket.send_json({

                "type": "error",

                "message": str(error)

            })

        except Exception:

            pass


    # ==========================================
    # CLEANUP
    # ==========================================

    finally:

        for task in tasks:

            if not task.done():

                task.cancel()

        if tasks:

            await asyncio.gather(

                *tasks,

                return_exceptions=True

            )

        try:

            await websocket.close()

        except Exception:

            pass

        print("SANA session closed")
