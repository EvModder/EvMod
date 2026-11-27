package net.evmodder.evmod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? 1.21.4 {
/*import java.util.function.Function;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.RenderType;*/
//?}
import net.evmodder.evmod.Configs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/** Draws a filled map's image over its item icon, in any slot. After the mod "Map in Slot" (Crec0, ella). */
//? >=26.1 {
@Mixin(net.minecraft.client.gui.GuiGraphicsExtractor.class)
//?} else {
/*@Mixin(net.minecraft.client.gui.GuiGraphics.class)*/
//?}
abstract class MixinGuiGraphicsMapInSlot{
	//? 1.21.4 {
	/*@Shadow public abstract PoseStack pose();
	@Shadow public abstract void blit(Function<Identifier, RenderType> renderType, Identifier texture, int x, int y, float u, float v,
			int width, int height, int textureWidth, int textureHeight);

	@Inject(method="renderItemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", at=@At("HEAD"))*/
	//?} else {
	@Shadow public abstract void blit(Identifier texture, int x0, int y0, int x1, int y1, float u0, float u1, float v0, float v1);

	//? >=26.1 {
	@Inject(method="itemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", at=@At("HEAD"))
	//?} else {
	/*@Inject(method="renderItemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", at=@At("HEAD"))*/
	//?}
	//?}
	private final void drawMapInSlot(Font _font, ItemStack stack, int x, int y, String _count, CallbackInfo _ci){
		if(!stack.is(Items.FILLED_MAP) || !Configs.Visuals.MAP_IN_SLOT.getBooleanValue()) return;
		final Minecraft client = Minecraft.getInstance();
		final MapId mapId = stack.get(DataComponents.MAP_ID);
		final MapItemSavedData state = mapId == null || client.level == null ? null : client.level.getMapData(mapId);
		if(state == null) return;
		// The image alone: a map's markers are about a pixel each at slot size, and collecting them allocates every frame.
		// With markers (unused; 1.21.11 calls it submitMapRenderState, 1.21.4 uses MapRenderer.render in drawSpecial at z 190):
//		client.getMapRenderer().extractRenderState(mapId, state, mapInSlot);  // One static MapRenderState: it is read at once
//		pose().pushMatrix();
//		pose().translate(x, y);
//		pose().scale(.125F, .125F);  // 128px map -> 16px slot
//		map(mapInSlot);
//		pose().popMatrix();
		final Identifier texture = client.getMapTextureManager().prepareMapTexture(mapId, state);
		//? 1.21.4 {
		/*pose().pushPose();
		pose().translate(0F, 0F, 190F);  // Above the item icon (150), below the stack count (200)
		blit(RenderType::guiTextured, texture, x, y, 0F, 0F, 16, 16, 16, 16);
		pose().popPose();*/
		//?} else {
		blit(texture, x, y, x+16, y+16, 0F, 1F, 0F, 1F);
		//?}
	}
}