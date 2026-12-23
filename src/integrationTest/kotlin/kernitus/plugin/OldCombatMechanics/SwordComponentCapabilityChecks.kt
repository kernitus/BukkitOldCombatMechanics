package kernitus.plugin.OldCombatMechanics

import io.kotest.matchers.shouldBe
import io.papermc.paper.datacomponent.DataComponentTypes.CONSUMABLE
import io.papermc.paper.datacomponent.item.Consumable
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation
import kernitus.plugin.OldCombatMechanics.paper.PaperSwordBlocking
import net.kyori.adventure.key.Key
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/** Modern-only assertions loaded after the component capability check. Fixtures here are synthetic stacks. */
internal object SwordComponentCapabilityChecks {
    fun faultySword(marked: Boolean = true): ItemStack =
        ItemStack(Material.DIAMOND_SWORD).also {
            it.setData(
                CONSUMABLE,
                checkNotNull(ItemStack(Material.BREAD).getData(CONSUMABLE))
                    .toBuilder()
                    .animation(ItemUseAnimation.BLOCK)
                    .build(),
            )
            if (marked) {
                val meta = it.itemMeta
                meta.persistentDataContainer.set(
                    org.bukkit.NamespacedKey("oldcombatmechanics", "sword_consumable"),
                    org.bukkit.persistence.PersistentDataType.BYTE,
                    1.toByte(),
                )
                it.itemMeta = meta
            }
        }

    fun assertSafeBlocking(stack: ItemStack) {
        val component = checkNotNull(stack.getData(CONSUMABLE))
        component.consumeSeconds() shouldBe 2_592_000f
        component.animation() shouldBe ItemUseAnimation.BLOCK
        component.hasConsumeParticles() shouldBe false
        component.consumeEffects().isEmpty() shouldBe true
        // The whole value includes the sound, which must be the builder's default.
        component shouldBe
            Consumable
                .consumable()
                .consumeSeconds(2_592_000f)
                .animation(ItemUseAnimation.BLOCK)
                .hasConsumeParticles(false)
                .effects(emptyList())
                .build()
    }

    private fun previousLegacySword(): ItemStack =
        faultySword().also {
            it.setData(
                CONSUMABLE,
                Consumable
                    .consumable()
                    .consumeSeconds(2_592_000f)
                    .animation(ItemUseAnimation.BLOCK)
                    .build(),
            )
        }

    /** A long-duration form that names a silent sound, as each server version represents it. */
    private fun silentSword(marked: Boolean = true): ItemStack =
        faultySword(marked).also {
            it.setData(
                CONSUMABLE,
                silenced(
                    Consumable
                        .consumable()
                        .consumeSeconds(2_592_000f)
                        .animation(ItemUseAnimation.BLOCK),
                ).hasConsumeParticles(false)
                    .effects(emptyList())
                    .build(),
            )
        }

    // Paper's builder takes a Key up to 26.3 and a nullable Sound from 26.4, where null is silence.
    private fun silenced(builder: Consumable.Builder): Consumable.Builder {
        val sound = Consumable.Builder::class.java.methods.single { it.name == "sound" }
        val silence =
            if (sound.parameterTypes.single() == Key::class.java) Key.key("minecraft:intentionally_empty") else null
        return sound.invoke(builder, silence) as Consumable.Builder
    }

    /** The same form with a direct sound holder, which differs from the public API's registry reference. */
    private fun nativeSilentSword(marked: Boolean = true): ItemStack =
        silentSword(marked).ensureServerConversions().also {
            val stack = SwordNativeUseChecks.heldStack(it)
            val current = nativeConsumable(stack)
            val silence = Class.forName("net.minecraft.sounds.SoundEvents").getField("EMPTY").get(null)
            val holder =
                Class
                    .forName("net.minecraft.core.Holder")
                    .getMethod("direct", Any::class.java)
                    .invoke(null, silence)
            val animation = current.javaClass.getMethod("animation").invoke(current)
            val component =
                current.javaClass.constructors
                    .single()
                    .newInstance(2_592_000f, animation, holder, false, emptyList<Any>())
            setNativeConsumable(stack, component)
        }

    private fun nativeConsumableType(): Any =
        Class.forName("net.minecraft.core.component.DataComponents").getField("CONSUMABLE").get(null)

    private fun nativeConsumable(stack: Any): Any {
        val componentType = Class.forName("net.minecraft.core.component.DataComponentType")
        return stack.javaClass.getMethod("get", componentType).invoke(stack, nativeConsumableType())
    }

    private fun setNativeConsumable(
        stack: Any,
        component: Any,
    ) {
        val componentType = Class.forName("net.minecraft.core.component.DataComponentType")
        val set =
            stack.javaClass.methods.first {
                it.name == "set" && it.parameterCount == 2 && it.parameterTypes[0] == componentType
            }
        set.invoke(stack, nativeConsumableType(), component)
    }

    fun repairsFaultyComponents() {
        val adapter = PaperSwordBlocking()
        val sword = faultySword()
        adapter.applyComponents(sword)
        assertSafeBlocking(sword)
        adapter.clearComponents(sword)
        sword.isDataOverridden(CONSUMABLE) shouldBe false
        val stale = faultySword()
        adapter.clearComponents(stale)
        stale.isDataOverridden(CONSUMABLE) shouldBe false
        listOf(previousLegacySword(), silentSword()).forEach { previous ->
            adapter.applyComponents(previous) shouldBe true
            assertSafeBlocking(previous)
            adapter.applyComponents(previous) shouldBe false
            adapter.clearComponents(previous)
            previous.isDataOverridden(CONSUMABLE) shouldBe false
        }
        listOf(previousLegacySword(), silentSword()).forEach { previous ->
            adapter.clearComponents(previous)
            previous.isDataOverridden(CONSUMABLE) shouldBe false
        }
        listOf(faultySword(false), silentSword(false)).forEach { foreign ->
            val original = foreign.clone()
            adapter.applyComponents(foreign)
            adapter.clearComponents(foreign)
            foreign shouldBe original
        }
        val changed = faultySword()
        changed.setData(CONSUMABLE, checkNotNull(changed.getData(CONSUMABLE)).toBuilder().consumeSeconds(4f).build())
        val changedComponent = changed.getData(CONSUMABLE)
        adapter.applyComponents(changed)
        adapter.clearComponents(changed)
        changed.getData(CONSUMABLE) shouldBe changedComponent
        val removed = faultySword()
        removed.unsetData(CONSUMABLE)
        val removalBefore = removed.isDataOverridden(CONSUMABLE)
        adapter.applyComponents(removed)
        adapter.clearComponents(removed)
        removed.hasData(CONSUMABLE) shouldBe false
        removed.isDataOverridden(CONSUMABLE) shouldBe removalBefore
    }

    fun hasComponent(stack: ItemStack?): Boolean = stack != null && stack.hasData(CONSUMABLE)

    fun hasRemoval(stack: ItemStack?): Boolean =
        stack != null && stack.isDataOverridden(CONSUMABLE) && !stack.hasData(CONSUMABLE)

    fun preservesOwnership() {
        legacyFallbackRestoresDefaults()
        val adapter = PaperSwordBlocking()
        val sword = ItemStack(Material.DIAMOND_SWORD)
        sword.setData(
            io.papermc.paper.datacomponent.DataComponentTypes.ATTRIBUTE_MODIFIERS,
            checkNotNull(sword.getData(io.papermc.paper.datacomponent.DataComponentTypes.ATTRIBUTE_MODIFIERS)),
        )
        val original = sword.clone()
        adapter.applyComponents(sword)
        sword.hasData(CONSUMABLE) shouldBe true
        adapter.clearComponents(sword)
        sword.isDataOverridden(CONSUMABLE) shouldBe false
        sword shouldBe original

        val removed = ItemStack(Material.IRON_SWORD)
        removed.unsetData(CONSUMABLE)
        val originalRemoval = removed.clone()
        adapter.applyComponents(removed)
        adapter.clearComponents(removed)
        removed shouldBe originalRemoval
        // Paper may canonicalise removal of an already absent default. Preserve its exact representation.
        removed.isDataOverridden(CONSUMABLE) shouldBe originalRemoval.isDataOverridden(CONSUMABLE)

        val foreign =
            Consumable
                .consumable()
                .consumeSeconds(3f)
                .animation(ItemUseAnimation.EAT)
                .build()
        val foreignSword = ItemStack(Material.DIAMOND_SWORD)
        foreignSword.setData(CONSUMABLE, foreign)
        val originalForeign = foreignSword.clone()
        adapter.applyComponents(foreignSword)
        adapter.clearComponents(foreignSword)
        foreignSword shouldBe originalForeign

        adapter.applyComponents(sword)
        sword.setData(CONSUMABLE, foreign)
        adapter.clearComponents(sword)
        sword.getData(CONSUMABLE) shouldBe foreign

        // A foreign native write has no OCM ownership marker and must survive lifecycle cleanup.
        val nativeSword = ItemStack(Material.IRON_SWORD).ensureServerConversions()
        val nativeBread = SwordNativeUseChecks.heldStack(ItemStack(Material.BREAD).ensureServerConversions())
        setNativeConsumable(SwordNativeUseChecks.heldStack(nativeSword), nativeConsumable(nativeBread))
        val beforeNativeCleanup = nativeSword.clone()
        adapter.applyComponents(nativeSword)
        adapter.clearComponents(nativeSword)
        nativeSword shouldBe beforeNativeCleanup

        val bread = ItemStack(Material.BREAD)
        val originalBread = bread.clone()
        adapter.applyComponents(bread)
        adapter.clearComponents(bread)
        bread shouldBe originalBread
        bread.unsetData(CONSUMABLE)
        hasRemoval(bread) shouldBe true
        val removedDefault = bread.clone()
        adapter.applyComponents(bread)
        adapter.clearComponents(bread)
        bread shouldBe removedDefault
        hasRemoval(bread) shouldBe true
    }

    fun legacyFallbackRestoresDefaults() {
        val patch = Class.forName("net.minecraft.core.component.DataComponentPatch")
        if (patch.methods.none { it.name == "entrySet" }) {
            println(
                "Legacy native component adapter unavailable: patch entrySet absent; public path verified separately",
            )
            return
        }
        val type = Class.forName("kernitus.plugin.OldCombatMechanics.paper.LegacySwordComponents")
        val constructor = type.getDeclaredConstructor().also { it.isAccessible = true }
        val adapter = constructor.newInstance()
        val apply = type.getMethod("applyComponents", ItemStack::class.java).also { it.isAccessible = true }
        val clear = type.getMethod("clearComponents", ItemStack::class.java).also { it.isAccessible = true }
        val item = ItemStack(Material.DIAMOND_SWORD).ensureServerConversions()
        val original = item.clone()
        apply.invoke(adapter, item)
        item.hasData(CONSUMABLE) shouldBe true
        assertSafeBlocking(item)
        clear.invoke(adapter, item) shouldBe true
        item shouldBe original
        item.isDataOverridden(CONSUMABLE) shouldBe false
        listOf(previousLegacySword().ensureServerConversions(), nativeSilentSword()).forEach { previous ->
            apply.invoke(adapter, previous) shouldBe true
            assertSafeBlocking(previous)
            apply.invoke(adapter, previous) shouldBe false
            clear.invoke(adapter, previous) shouldBe true
            previous.isDataOverridden(CONSUMABLE) shouldBe false
        }
        listOf(previousLegacySword().ensureServerConversions(), nativeSilentSword()).forEach { stale ->
            clear.invoke(adapter, stale) shouldBe true
            stale.isDataOverridden(CONSUMABLE) shouldBe false
        }
        val foreign = nativeSilentSword(marked = false)
        val originalForeign = foreign.clone()
        apply.invoke(adapter, foreign) shouldBe false
        clear.invoke(adapter, foreign) shouldBe false
        foreign shouldBe originalForeign
    }

    fun worksWithoutNativeDiscovery(player: Player) {
        val parent = PaperSwordBlocking::class.java.classLoader
        var nativeLookups = 0
        val loader =
            object : ClassLoader(parent) {
                override fun loadClass(
                    name: String,
                    resolve: Boolean,
                ): Class<*> {
                    if (name.startsWith("net.minecraft.")) {
                        nativeLookups++
                        throw ClassNotFoundException("Native access forbidden: $name")
                    }
                    val adapterPackage = "kernitus.plugin.OldCombatMechanics.paper."
                    if (!name.startsWith(adapterPackage)) return super.loadClass(name, resolve)
                    val loaded =
                        findLoadedClass(name) ?: run {
                            val resource = name.replace('.', '/') + ".class"
                            val bytes = checkNotNull(parent.getResourceAsStream(resource)).use { it.readBytes() }
                            defineClass(name, bytes, 0, bytes.size)
                        }
                    if (resolve) resolveClass(loaded)
                    return loaded
                }
            }
        val type = loader.loadClass(PaperSwordBlocking::class.java.name)
        val adapter = type.getConstructor().newInstance()
        val sword = ItemStack(Material.DIAMOND_SWORD)
        type.getMethod("applyComponents", ItemStack::class.java).invoke(adapter, sword)
        sword.hasData(CONSUMABLE) shouldBe true
        type.getMethod("hasConsumableComponent", ItemStack::class.java).invoke(adapter, sword) shouldBe true
        type.getMethod("isBlockingSword", Player::class.java).invoke(adapter, player) shouldBe false
        type.getMethod("clearComponents", ItemStack::class.java).invoke(adapter, sword)
        sword.isDataOverridden(CONSUMABLE) shouldBe false
        nativeLookups shouldBe 0
    }
}
