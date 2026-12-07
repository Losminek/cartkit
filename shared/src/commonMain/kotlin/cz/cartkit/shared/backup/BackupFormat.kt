package cz.cartkit.shared.backup

/** Handles are platform-owned so a ZIP need never be materialized as a single byte array. */
interface BackupFormat<F, out Preview> {
    fun read(input: F, scratch: F, local: DataSnapshot = DataSnapshot()): Preview
    /** Returns the number of omitted images (a photo and its thumbnail count as one) from the completed export. */
    fun export(snapshot: DataSnapshot, root: F, scratch: F, output: F, appVersion: String, logos: Boolean): Int
}
