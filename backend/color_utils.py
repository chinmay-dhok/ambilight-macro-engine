import colorsys

def rgb_to_tuya_hsv(r: int, g: int, b: int) -> dict:
    """
    Converts RGB (0-255) to Tuya's colour_data_v2 JSON structure:
    {"h": 0-360, "s": 0-1000, "v": 0-1000}
    """
    r_norm, g_norm, b_norm = r / 255.0, g / 255.0, b / 255.0
    h_norm, s_norm, v_norm = colorsys.rgb_to_hsv(r_norm, g_norm, b_norm)
    
    h = int(round(h_norm * 360.0)) % 360
    # Enhance saturation for vibrant ambient projection
    s = int(round(min(1.0, s_norm * 1.35) * 1000.0))
    # Ensure minimum brightness floor (25%) so tubelight stays on and visible
    v = int(round(max(0.25, v_norm) * 1000.0))
    
    return {"h": h, "s": s, "v": v}

def rgb_to_tuya_hex(r: int, g: int, b: int) -> str:
    """
    Legacy hex format for older devices.
    """
    hsv = rgb_to_tuya_hsv(r, g, b)
    return f"{hsv['h']:04x}{hsv['s']:04x}{hsv['v']:04x}"
