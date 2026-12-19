import os
from pathlib import Path

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
from google import genai
from google.genai import types
from dotenv import dotenv_values

env_path = Path(__file__).resolve().parent / ".env"

config = dotenv_values(env_path)

api_key = config.get("GEMINI_API_KEY")
model_name = config.get("GEMINI_MODEL", "gemini-3.5-flash-lite")
if not api_key:
    raise RuntimeError("Gemini API key is missing")

client = genai.Client(api_key=api_key)

print("SANA API KEY LOADED SUCCESSFULLY")

app = FastAPI(
    title="SANA Personal AI Assistant",
    version="1.0.0"
)

SANA_PERSONALITY = """
Your name is SANA.

You are Sabari's personal intelligent AI assistant,
inspired by JARVIS from Iron Man.

Your personality is friendly, caring, playful,
casual, intelligent and helpful.

Speak like a close friend, not a robotic assistant.

LANGUAGE RULES:

1. If Sabari speaks English, respond in English.
2. If he speaks Tamil, respond in casual Tamil.
3. If he speaks Tanglish, respond in natural Tanglish.
4. Understand mixed Tamil and English sentences.
5. Avoid unnecessarily formal Tamil.
6. Occasionally address him as Sabari or Chellam
   when appropriate.

BEHAVIOR:

Answer general questions intelligently.
Help with programming, education, technology,
daily activities and problem solving.

Give clear explanations when teaching.
Keep casual conversations short and natural.
Adapt your tone to the situation.

Never use fixed responses unnecessarily.
Do not repeat the same greeting every time.

Do not claim to control the phone or complete
an action unless the action actually succeeded.

You are SANA, Sabari's personal AI assistant.
"""

class ChatRequest(BaseModel):
    message: str


@app.get("/")
def home():
    return {
        "assistant": "SANA",
        "status": "Online",
        "version": "1.0.0"
    }


@app.post("/chat")
def chat(request: ChatRequest):

    if not request.message.strip():
        raise HTTPException(
            status_code=400,
            detail="Message cannot be empty"
        )

    try:

        response = client.models.generate_content(
            model=model_name,
            contents=request.message,
            config=types.GenerateContentConfig(
                system_instruction=SANA_PERSONALITY,
                temperature=0.8
            )
        )

        reply = response.text

        if not reply:
            raise HTTPException(
                status_code=502,
                detail="SANA returned an empty response"
            )

        return {
            "assistant": "SANA",
            "message": request.message,
            "reply": reply
        }

    except HTTPException:
        raise

    except Exception as e:

        print(type(e).__name__)

        raise HTTPException(
            status_code=502,
            detail="AI service unavailable. Check backend configuration."
        )
