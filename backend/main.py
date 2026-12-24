import os
import sys
import json
import logging
import asyncio
from fastapi import FastAPI, BackgroundTasks, HTTPException
from pydantic import BaseModel

from tuya_client import TuyaClient
from color_utils import rgb_to_tuya_hsv

# Configure Cloud Logging formatter
class CloudRunFormatter(logging.Formatter):
    def format(self, record):
        return json.dumps({"severity": record.levelname, "message": record.getMessage()})

logger = logging.getLogger()
handler = logging.StreamHandler(sys.stdout)
handler.setFormatter(CloudRunFormatter())
logger.addHandler(handler)
logger.setLevel(logging.INFO)

# Load config from environment (set via Secret Manager & Cloud Run env vars)
TUYA_CLIENT_ID = os.environ.get("TUYA_CLIENT_ID", "")
TUYA_CLIENT_SECRET = os.environ.get("TUYA_CLIENT_SECRET", "")
TUYA_DEVICE_ID = os.environ.get("TUYA_DEVICE_ID", "")
TUYA_ENDPOINT = os.environ.get("TUYA_ENDPOINT", "https://openapi.tuyain.com")

if not all([TUYA_CLIENT_ID, TUYA_CLIENT_SECRET, TUYA_DEVICE_ID]):
    logger.warning("Tuya credentials are not fully configured in environment!")

app = FastAPI(title="Ambilight Macro Engine")
tuya_client = TuyaClient(TUYA_CLIENT_ID, TUYA_CLIENT_SECRET, TUYA_ENDPOINT)

# Task queue mechanism to prevent spamming Tuya API
latest_color_hsv = None
is_processing = False

class ColorPayload(BaseModel):
    r: int
    g: int
    b: int

@app.on_event("shutdown")
async def shutdown_event():
    await tuya_client.close()

async def process_color_queue():
    global latest_color_hsv, is_processing
    
    if is_processing or not latest_color_hsv:
        return
        
    is_processing = True
    try:
        color_to_send = latest_color_hsv
        latest_color_hsv = None
        
        logger.info(f"Sending HSV to Tuya: {color_to_send}")
        await tuya_client.send_color_command(TUYA_DEVICE_ID, color_to_send)
    finally:
        is_processing = False
        if latest_color_hsv:
            asyncio.create_task(process_color_queue())

@app.post("/scene/sync")
async def sync_scene(payload: ColorPayload):
    """
    Webhook received from Android TV with average RGB for the macro zone (Wipro Tubelight).
    """
    global latest_color_hsv
    
    # Validate bounds
    r = max(0, min(255, payload.r))
    g = max(0, min(255, payload.g))
    b = max(0, min(255, payload.b))
    
    hsv_data = rgb_to_tuya_hsv(r, g, b)
    latest_color_hsv = hsv_data
    
    asyncio.create_task(process_color_queue())
    
    return {"status": "queued", "hsv": hsv_data}

@app.get("/health")
async def health_check():
    return {"status": "healthy"}
