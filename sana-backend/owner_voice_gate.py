from collections import deque
from urllib.request import Request, urlopen
import asyncio
import json
import webrtcvad


class OwnerVoiceGate:

    SAMPLE_RATE = 16000

    FRAME_MS = 20
    FRAME_BYTES = 640

    PRE_ROLL_FRAMES = 15
    START_SPEECH_FRAMES = 3
    END_SILENCE_FRAMES = 35

    MIN_VOICED_FRAMES = 25
    MAX_FRAMES = 750

    def __init__(self):

        self.vad = webrtcvad.Vad(1)

        self.pending = bytearray()

        self.pre_roll = deque(
            maxlen=self.PRE_ROLL_FRAMES
        )

        self.frames = []

        self.active = False
        self.start_count = 0
        self.silence_count = 0
        self.voiced_count = 0

        self.discard_until_silence = False

    def reset(self):

        self.frames.clear()
        self.pre_roll.clear()

        self.active = False
        self.start_count = 0
        self.silence_count = 0
        self.voiced_count = 0

    def verify(self, pcm):

        try:

            request = Request(
                "http://127.0.0.1:8001/verify",
                data=pcm,
                headers={
                    "Content-Type":
                    "application/octet-stream"
                },
                method="POST"
            )

            with urlopen(request, timeout=5) as response:

                result = json.loads(
                    response.read()
                )

            verified = (
                result.get("success") is True
                and result.get("verified") is True
            )

            print(
                "OWNER VOICE:",
                "ACCEPTED" if verified else "REJECTED",
                "Similarity:",
                result.get("similarity"),
                "Duration:",
                round(len(pcm) / 32000, 2)
            )

            return verified

        except Exception as error:

            print(
                "SPEAKER VERIFICATION UNAVAILABLE:",
                error
            )

            return False

    def process_frame(self, frame):

        speech = self.vad.is_speech(
            frame,
            self.SAMPLE_RATE
        )

        if self.discard_until_silence:

            if speech:
                self.silence_count = 0
            else:
                self.silence_count += 1

            if self.silence_count >= self.END_SILENCE_FRAMES:

                self.reset()
                self.discard_until_silence = False

            return None

        if not self.active:

            self.pre_roll.append(
                (frame, speech)
            )

            if speech:
                self.start_count += 1
            else:
                self.start_count = 0

            if self.start_count < self.START_SPEECH_FRAMES:
                return None

            self.active = True

            self.frames = [
                item[0] for item in self.pre_roll
            ]

            self.voiced_count = sum(
                int(item[1])
                for item in self.pre_roll
            )

            self.pre_roll.clear()

            print("VAD: SPEECH STARTED")

            return None

        self.frames.append(frame)

        if speech:

            self.voiced_count += 1
            self.silence_count = 0

        else:

            self.silence_count += 1

        if len(self.frames) >= self.MAX_FRAMES:

            self.reset()
            self.discard_until_silence = True

            print("VAD: AUDIO LIMIT REACHED")

            return None

        if self.silence_count < self.END_SILENCE_FRAMES:
            return None

        voiced_ms = self.voiced_count * self.FRAME_MS

        if self.voiced_count < self.MIN_VOICED_FRAMES:

            self.reset()

            print(
                "VAD: SHORT SPEECH DISCARDED",
                voiced_ms,
                "ms"
            )

            return None

        trim = max(
            0,
            self.silence_count - 5
        )

        selected = (
            self.frames[:-trim]
            if trim
            else self.frames
        )

        utterance = b"".join(selected)

        self.reset()

        print(
            "VAD: SPEECH COMPLETED",
            "Voiced:",
            voiced_ms,
            "ms"
        )

        return utterance

    async def process(self, pcm):

        if not pcm or len(pcm) % 2:

            self.pending.clear()
            self.reset()
            self.discard_until_silence = True

            return None

        self.pending.extend(pcm)

        while len(self.pending) >= self.FRAME_BYTES:

            frame = bytes(
                self.pending[:self.FRAME_BYTES]
            )

            del self.pending[:self.FRAME_BYTES]

            utterance = self.process_frame(frame)

            if utterance is None:
                continue

            verified = await asyncio.to_thread(
                self.verify,
                utterance
            )

            if verified:
                return utterance

        return None

