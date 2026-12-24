import os
import time
import hmac
import hashlib
import httpx
import logging

logger = logging.getLogger("tuya_client")

class TuyaClient:
    def __init__(self, client_id: str, client_secret: str, endpoint: str):
        self.client_id = client_id
        self.client_secret = client_secret
        self.endpoint = endpoint.rstrip('/')
        
        self.access_token = None
        self.token_expire_time = 0
        
        # httpx client for reuse
        self.http_client = httpx.AsyncClient(base_url=self.endpoint, timeout=5.0)

    def _get_t(self) -> str:
        return str(int(time.time() * 1000))

    def _sign_token_request(self, t: str) -> str:
        """Sign request for getting a token with Tuya v2 signing algorithm"""
        path = "/v1.0/token?grant_type=1"
        method = "GET"
        content_sha256 = hashlib.sha256(b"").hexdigest()
        string_to_sign = f"{method}\n{content_sha256}\n\n{path}"
        msg = self.client_id + t + string_to_sign
        sign = hmac.new(
            self.client_secret.encode('utf-8'),
            msg.encode('utf-8'),
            hashlib.sha256
        ).hexdigest().upper()
        return sign

    def _sign_business_request(self, t: str, nonce: str, method: str, url: str, body_str: str) -> str:
        """Sign request for business APIs"""
        content_sha256 = hashlib.sha256(body_str.encode('utf-8')).hexdigest().lower()
        string_to_sign = f"{method}\n{content_sha256}\n\n{url}"
        
        msg = self.client_id + self.access_token + t + nonce + string_to_sign
        sign = hmac.new(
            self.client_secret.encode('utf-8'),
            msg.encode('utf-8'),
            hashlib.sha256
        ).hexdigest().upper()
        return sign

    async def _ensure_token(self):
        """Ensure we have a valid access token"""
        now = time.time()
        # Refresh 5 minutes before expiry to be safe
        if self.access_token and self.token_expire_time > now + 300:
            return

        t = self._get_t()
        sign = self._sign_token_request(t)
        
        headers = {
            "client_id": self.client_id,
            "sign": sign,
            "t": t,
            "sign_method": "HMAC-SHA256"
        }
        
        url = "/v1.0/token?grant_type=1"
        try:
            response = await self.http_client.get(url, headers=headers)
            response.raise_for_status()
            data = response.json()
            
            if data.get("success"):
                result = data.get("result", {})
                self.access_token = result.get("access_token")
                # expire_time is usually 7200 seconds
                expires_in = result.get("expire_time", 7200)
                self.token_expire_time = time.time() + expires_in
                logger.info("Successfully fetched new Tuya access token")
            else:
                logger.error(f"Failed to get token: {data.get('msg')}")
        except Exception as e:
            logger.error(f"Error fetching token: {e}")

    async def send_color_command(self, device_id: str, hsv_data: dict):
        """Send color command to a device using colour_data_v2 and ensuring switch_led is True"""
        await self._ensure_token()
        if not self.access_token:
            logger.error("Cannot send command, no access token available")
            return False
            
        t = self._get_t()
        nonce = "" # Empty nonce is allowed by Tuya if we don't need replay protection
        url = f"/v1.0/iot-03/devices/{device_id}/commands"
        
        # Ensure light is switched on and updated via colour_data_v2
        payload = {
            "commands": [
                {"code": "switch_led", "value": True},
                {"code": "work_mode", "value": "colour"},
                {"code": "colour_data_v2", "value": hsv_data}
            ]
        }
        
        import json
        body_str = json.dumps(payload, separators=(',', ':'))
        sign = self._sign_business_request(t, nonce, "POST", url, body_str)
        
        headers = {
            "client_id": self.client_id,
            "access_token": self.access_token,
            "sign": sign,
            "t": t,
            "sign_method": "HMAC-SHA256",
            "Content-Type": "application/json"
        }
        
        try:
            response = await self.http_client.post(url, headers=headers, content=body_str)
            response.raise_for_status()
            data = response.json()
            if data.get("success"):
                return True
            else:
                logger.error(f"Failed to send command: {data.get('msg')}")
                return False
        except Exception as e:
            logger.error(f"Error sending command: {e}")
            return False

    async def close(self):
        await self.http_client.aclose()
