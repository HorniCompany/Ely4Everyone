package dev.ely4everyone.mod.ui

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
//? if >=26.4 {
/*import net.minecraft.client.renderer.texture.ExternalTextureProvider
import net.minecraft.client.renderer.texture.TextureResources
*///?} else
import net.minecraft.client.renderer.texture.DynamicTexture

/**
 * An image from memory (the skin preview), registered in the texture manager under [id] until [close].
 *
 * Up to 26.3 this is a DynamicTexture. 26.4 removed it: the image is uploaded with
 * TextureResources.from2dImage and registered through an ExternalTextureProvider, the way vanilla's
 * SkinTextureDownloader does it.
 */
class ImageTexture private constructor(
    val id: Identifier,
    private val release: () -> Unit,
) : AutoCloseable {

    override fun close() = release()

    companion object {
        /** Takes ownership of [image]. Call on the client thread. */
        fun register(minecraft: Minecraft, id: Identifier, image: NativeImage): ImageTexture {
            val textureManager = minecraft.textureManager
            //? if >=26.4 {
            /*val resources = image.use { TextureResources.from2dImage({ id.toString() }, it) }
            textureManager.registerProvider(id, ExternalTextureProvider(resources))
            return ImageTexture(id) {
                textureManager.release(id)
                resources.close()
            }
            *///?} else {
            val texture = DynamicTexture({ id.toString() }, image)
            textureManager.register(id, texture)
            return ImageTexture(id) { texture.close() }
            //?}
        }
    }
}
