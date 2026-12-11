package cz.cartkit.shared.flyer

import android.content.res.AssetManager

class AssetRecipeSource(private val assets: AssetManager) : BundledRecipeSource {
    override fun read(): BundleBytes {
        val dir = "flyer/recipes"
        val manifest = assets.open("$dir/manifest.json").bounded(MANIFEST_BYTES)
        val names = assets.list(dir).orEmpty().filter { it != "manifest.json" }
        need(names.size <= BUNDLE_FILES, BundleError.LIMIT)
        var total = 0
        val files = names.associateWith { name ->
            checkPath(name, schema = 1)
            assets.open("$dir/$name").bounded(minOf(RECIPE_BYTES, BUNDLE_BYTES - total)).also { total += it.size }
        }
        return BundleBytes(Envelope(manifest, byteArrayOf()), files)
    }
}
