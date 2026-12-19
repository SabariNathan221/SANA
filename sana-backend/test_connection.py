import asyncio
import websockets


async def test_connection():

    url = "ws://127.0.0.1:8000/ws/live"

    print("Connecting to SANA...")

    try:

        async with websockets.connect(url) as ws:

            print("WebSocket connected successfully")

            response = await asyncio.wait_for(
                ws.recv(),
                timeout=30
            )

            print("Server response:", response)

    except Exception as e:

        print("Connection failed:", str(e))


asyncio.run(test_connection())