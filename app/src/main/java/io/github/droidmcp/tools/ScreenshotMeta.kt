package io.github.droidmcp.tools

/**
 * Builds the JSON text line that accompanies every screenshot image.
 *
 * [region] is the device-pixel rectangle the image shows (the whole frame for an uncropped
 * screenshot), [imageW] / [imageH] are the encoded pixel size, and `scale_x` / `scale_y` map image
 * pixels back to device pixels: `device_x = region_x + px / scale_x`,
 * `device_y = region_y + py / scale_y`.
 */
internal fun screenshotMetadata(
    region: ImageRegion,
    imageW: Int,
    imageH: Int,
    changed: Boolean? = null,
    cells: Int? = null,
    baseline: String? = null,
): String {
    val parts = ArrayList<String>()
    parts += "\"region\":\"${region.x},${region.y},${region.w},${region.h}\""
    parts += "\"image\":\"${imageW}x${imageH}\""
    parts += "\"scale_x\":${imageW.toDouble() / region.w}"
    parts += "\"scale_y\":${imageH.toDouble() / region.h}"
    if (changed != null) parts += "\"changed\":$changed"
    cells?.let { parts += "\"cells\":$it" }
    baseline?.let { parts += "\"baseline\":\"$it\"" }
    return "{" + parts.joinToString(",") + "}"
}
