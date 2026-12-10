package dev.eiscam

object EisPresets {
    data class Preset(val id: String, val name: String, val processor: String, val category: String)
    val list = listOf(
        Preset("32772", "Standard EIS 30FPS", "Snapdragon (Redmi Note 9 Pro, Mi 10T Pro, Mi 8)", "Universal"),
        Preset("61444", "Main Video Stab 60FPS / viewfinder fix", "Snapdragon (Poco X3, Poco F2 Pro, Mi 9T Pro, A52s)", "Universal"),
        Preset("61448", "Multi-lens Photo/Video compat", "Snapdragon general", "Universal"),
        Preset("32781", "Ultrawide 1080p EIS", "MediaTek (Redmi Note 10, Oppo)", "MediaTek"),
        Preset("32783", "Mi Video EIS Pro", "MediaTek", "MediaTek"),
        Preset("32797", "Video EIS 8K", "MediaTek", "MediaTek"),
        Preset("32888", "Mi Video HFR120", "MediaTek", "MediaTek"),
        Preset("33045", "OP SM8150 Super Steady", "MediaTek SM8150", "MediaTek"),
        Preset("32828", "60FPS older Xiaomi", "Xiaomi Mi 8", "Xiaomi"),
        Preset("32768", "Mi Video High Speed", "Xiaomi", "Xiaomi"),
        Preset("32769", "Mi Vendor Start/Back", "Xiaomi", "Xiaomi"),
        Preset("32776", "Mi Panorama", "Xiaomi", "Xiaomi"),
        Preset("32780", "Mi Live", "Xiaomi", "Xiaomi"),
        Preset("33009", "Mi Front Portrait", "Xiaomi", "Xiaomi"),
        Preset("33012", "Mi Auto Zoom", "Xiaomi", "Xiaomi"),
        Preset("36864", "Mi Portrait & Dual Bokeh", "Xiaomi", "Xiaomi"),
        Preset("32770", "Snapdragon 855 EIS", "Qualcomm SD855", "Qualcomm"),
        Preset("40962", "Snapdragon 865/870 EIS", "Qualcomm SD865/870", "Qualcomm"),
        Preset("33041", "Snapdragon 8+ Gen1 EIS", "Qualcomm SD 8+ Gen1", "Qualcomm"),
        Preset("61456", "Snapdragon 8+ Gen2 EIS", "Qualcomm SD 8+ Gen2", "Qualcomm"),
        Preset("40987", "OP SM8250 Video EIS", "Qualcomm SM8250", "Qualcomm"),
        Preset("33043", "OP SM8150 EIS/EIS30", "Qualcomm SM8150", "Qualcomm"),
        Preset("61460", "OP SM8250 Video Night", "Qualcomm SM8250", "Qualcomm"),
        Preset("61442", "Samsung alternative EIS", "Samsung Exynos/Snapdragon", "Samsung"),
    )
}
