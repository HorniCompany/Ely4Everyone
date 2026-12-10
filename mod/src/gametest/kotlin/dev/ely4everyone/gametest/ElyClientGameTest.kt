package dev.ely4everyone.gametest

import com.mojang.authlib.GameProfile
import com.mojang.blaze3d.platform.NativeImage
import dev.ely4everyone.mod.ui.ElyAuthScreen
import dev.ely4everyone.mod.ui.ElyIconButton
import dev.ely4everyone.mod.ui.ImageTexture
import java.net.ServerSocket
import java.util.Optional
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CompletableFuture
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.locale.Language
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.PlayerSkin
import net.minecraft.world.level.levelgen.presets.WorldPresets

/**
 * The real game, on every Minecraft version the mod is built for (CI: xvfb on Linux).
 * No Ely.by login here: the client plays offline, so these checks cover what works without one -
 * the mod loads, its UI, other players' Ely.by skins by nick, and names that used to crash.
 * Screenshots end up in build/run/clientGameTest/screenshots.
 */
@Suppress("UnstableApiUsage")
class ElyClientGameTest : FabricClientGameTest {
    override fun runTest(context: ClientGameTestContext) {
        // CI runners have 2 cores and software OpenGL. The client and the integrated server tick in
        // lockstep in game tests, so a slow frame stalls the server too: the blurred menu background
        // behind 1.21.11's world loading screen alone made the world load time out.
        context.runOnClient<RuntimeException> { mc ->
            mc.options.menuBackgroundBlurriness().set(0)
            mc.options.renderDistance().set(2)
            mc.options.simulationDistance().set(5)
            mc.options.framerateLimit().set(30)
        }
        titleScreenHasElyButton(context)
        elyScreenOpens(context, "ely-screen-en")
        skinsByNick(context)
        imageTexture(context)
        singleplayer(context)
        dedicatedServer(context)
        russian(context)
    }

    private fun titleScreenHasElyButton(context: ClientGameTestContext) {
        context.waitForScreen(TitleScreen::class.java)
        val found = context.computeOnClient<Boolean, RuntimeException> { mc ->
            currentScreen(mc)?.children()?.any { it is ElyIconButton } == true
        }
        check(found) { "no Ely.by button on the title screen" }
        context.takeScreenshot("title-screen")
    }

    private fun elyScreenOpens(context: ClientGameTestContext, screenshot: String) {
        val title = context.computeOnClient<Screen, RuntimeException> { mc ->
            currentScreen(mc) ?: error("no screen to return to")
        }
        context.setScreen { ElyAuthScreen(title) }
        context.waitForScreen(ElyAuthScreen::class.java)
        context.waitTicks(30) // the panel slides in for 0.7 s
        context.takeScreenshot(screenshot)
        context.setScreen { title }
        context.waitForScreen(TitleScreen::class.java)
    }

    /** SkinManager.get goes through our mixin: Ely.by skin by nick, never a crash on odd names. */
    private fun skinsByNick(context: ClientGameTestContext) {
        val ely = skinOf(context, "ErickSkrauch")
        check(ely.isPresent && isDownloaded(ely.get())) {
            "ErickSkrauch should wear the Ely.by skin, got ${ely.map { it.body().texturePath() }}"
        }
        for (name in listOf("Bad Name", "§cAdmin", "a/b")) {
            val skin = skinOf(context, name)
            check(skin.map { !isDownloaded(it) }.orElse(true)) { "'$name' must not get a downloaded skin" }
        }
    }

    /**
     * The skin preview of the Ely screen is an image from memory registered as a texture. Its API
     * changed completely in 26.4 (DynamicTexture removed), and the preview needs a login, so it is
     * checked here directly.
     */
    private fun imageTexture(context: ClientGameTestContext) {
        context.runOnClient<RuntimeException> { mc ->
            val id = Identifier.fromNamespaceAndPath("ely4everyone", "gametest/image_texture")
            val image = NativeImage(64, 64, true).apply { fillRect(0, 0, 64, 64, 0xFF3BA55C.toInt()) }
            val missing = mc.textureManager.getTexture(MissingTextureAtlasSprite.getLocation())
            ImageTexture.register(mc, id, image).use {
                check(mc.textureManager.getTexture(id) !== missing) { "the image texture is not registered" }
            }
        }
    }

    private fun singleplayer(context: ClientGameTestContext) {
        val watchdog = serverThreadWatchdog()
        context.worldBuilder().adjustSettings { state ->
            // Superflat generates instantly; the default world timed out on CI (1.21.11).
            val presets = state.normalPresetList + state.altPresetList
            println("[ely4everyone-gametest] world presets: " + presets.map { it.preset()?.unwrapKey()?.orElse(null) })
            val flat = presets.firstOrNull { it.preset()?.`is`(WorldPresets.FLAT) == true }
                ?: error("no superflat preset among $presets")
            state.setWorldType(flat)
            println("[ely4everyone-gametest] world type: " + state.worldType.preset()?.unwrapKey()?.orElse(null))
        }.create().use { world ->
            context.waitTicks(100)
            summonMannequins { world.server.runCommand(it) }
            context.waitTicks(100)
            context.takeScreenshot("singleplayer")
        }
        watchdog.interrupt()
    }

    /** CI diagnostics: prints where the integrated server thread is while the world loads. */
    private fun serverThreadWatchdog(): Thread = Thread({
        try {
            Thread.sleep(10_000)
            repeat(6) {
                Thread.getAllStackTraces().filterKeys { it.name == "Server thread" || it.name.startsWith("Worker-Main") }
                    .forEach { (thread, stack) ->
                        println("[ely4everyone-gametest] ${thread.name} ${thread.state}:\n" +
                            stack.take(25).joinToString("\n") { "    at $it" })
                    }
                Thread.sleep(10_000)
            }
        } catch (_: InterruptedException) {
        }
    }, "ely4everyone-gametest-watchdog").apply { isDaemon = true; start() }

    private fun dedicatedServer(context: ClientGameTestContext) {
        val properties = Properties().apply {
            setProperty("level-type", "minecraft:flat")
            setProperty("generate-structures", "false")
            setProperty("view-distance", "3")
            setProperty("simulation-distance", "5")
            // Not 25565: on a dev PC that port may be taken by a real server or a port proxy.
            setProperty("server-port", ServerSocket(0).use { it.localPort }.toString())
        }
        context.worldBuilder().createServer(properties).use { server ->
            server.connect().use {
                context.waitTicks(100)
                summonMannequins { server.runCommand(it) }
                context.waitTicks(100)
                context.takeScreenshot("dedicated-server")
            }
        }
    }

    /** Russian client: Russian text; everything else falls back to English. */
    private fun russian(context: ClientGameTestContext) {
        context.runOnClient<RuntimeException> { mc ->
            mc.options.languageCode = "ru_ru"
            mc.languageManager.setSelected("ru_ru")
            mc.reloadResourcePacks()
        }
        context.waitFor({ Language.getInstance().getOrDefault("ely4everyone.button.login") == "Войти через Ely.by" }, 20 * 60)
        context.waitForScreen(TitleScreen::class.java)
        context.waitTicks(60) // let the resource reload overlay fade out before the screenshot
        elyScreenOpens(context, "ely-screen-ru")
    }

    private fun skinOf(context: ClientGameTestContext, name: String): Optional<PlayerSkin> {
        val profile = GameProfile(UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray()), name)
        val future = context.computeOnClient<CompletableFuture<Optional<PlayerSkin>>, RuntimeException> { mc ->
            mc.skinManager.get(profile)
        }
        context.waitFor({ future.isDone }, 20 * 30)
        check(!future.isCompletedExceptionally) { "skin lookup for '$name' failed" }
        return future.join()
    }

    /** Downloaded skins are registered as minecraft:skins/<hash>, the built-in ones under entity/player. */
    private fun isDownloaded(skin: PlayerSkin): Boolean = skin.body().texturePath().path.startsWith("skins/")

    private fun summonMannequins(run: (String) -> Unit) {
        // Mannequins (1.21.9+) draw a player skin for a profile name; the odd name must not crash rendering.
        run("""execute as @p at @s run summon minecraft:mannequin ^-1 ^ ^3 {profile:{name:"ErickSkrauch"}}""")
        run("""execute as @p at @s run summon minecraft:mannequin ^1 ^ ^3 {profile:{name:"Bad Name"}}""")
    }

    private fun currentScreen(mc: Minecraft): Screen? =
        //? if >=26.2 {
        /*mc.gui.screen()
        *///?} else
        mc.screen
}
