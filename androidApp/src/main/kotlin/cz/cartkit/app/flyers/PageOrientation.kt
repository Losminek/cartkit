package cz.cartkit.app.flyers

import cz.cartkit.shared.chain.RasterType
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pages with EXIF use the viewer's decoder even if the orientation tag is missing or malformed. */
internal fun useDisplayDecoder(bytes: ByteArray, format: RasterType): Boolean {
    val data = ByteBuffer.wrap(bytes)
    if (format == RasterType.JPEG) {
        var offset = 2
        while (offset < bytes.size && bytes[offset] == 0xff.toByte()) {
            while (offset < bytes.size && bytes[offset] == 0xff.toByte()) offset++
            if (offset >= bytes.size) return true
            val marker = bytes[offset++].toInt() and 255
            if (marker == 0xe1) return true // APP1 can carry EXIF or XMP.
            if (marker == 0xda || marker == 0xd9) return false
            if (marker == 1 || marker in 0xd0..0xd7) continue
            if (bytes.size - offset < 2) return true
            val size = data.getShort(offset).toInt() and 0xffff
            if (size !in 2..bytes.size - offset) return true
            offset += size
        }
        return true
    }
    val png = format == RasterType.PNG
    val overhead = if (png) 12 else 8 // PNG includes a four-byte CRC.
    var offset = if (png) 8 else 12
    while (bytes.size - offset >= overhead) {
        data.order(ByteOrder.BIG_ENDIAN)
        val type = data.getInt(if (png) offset + 4 else offset)
        if (type == (if (png) 0x65584966 else 0x45584946)) return true // eXIf or EXIF
        if (!png) data.order(ByteOrder.LITTLE_ENDIAN)
        val size = data.getInt(if (png) offset else offset + 4)
        if (size !in 0..bytes.size - offset - overhead) return true
        offset += overhead + size + (if (png) 0 else size % 2)
    }
    return offset != bytes.size
}
