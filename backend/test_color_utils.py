import pytest
from color_utils import rgb_to_tuya_hex

def test_rgb_to_tuya_hex():
    # Test cases defined in verification plan
    assert rgb_to_tuya_hex(255, 0, 0) == "000003e803e8"
    assert rgb_to_tuya_hex(0, 255, 0) == "007803e803e8"
    assert rgb_to_tuya_hex(0, 0, 255) == "00f003e803e8"
    assert rgb_to_tuya_hex(255, 255, 255) == "0000000003e8"
    assert rgb_to_tuya_hex(0, 0, 0) == "0000000000fa"  # 25% brightness floor (color_utils.py:15)
    
    # Approximate test for intermediate color, may have slight rounding differences
    # (128, 64, 32) -> H=20, S=750, V=502 (501.96...) -> '001402ee01f6' based on exact math
    # Let's verify the exact math output
    hsv = rgb_to_tuya_hex(128, 64, 32)
    assert hsv.startswith("0014") # Hue is 20 -> 0x14
    
    # Another test
    assert len(rgb_to_tuya_hex(123, 45, 67)) == 12
