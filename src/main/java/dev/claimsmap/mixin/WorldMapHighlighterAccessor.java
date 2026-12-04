package dev.claimsmap.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import xaero.common.mods.WorldMapHighlighter;
import xaero.map.highlight.AbstractHighlighter;

/** The minimap's wrapper around a World Map highlighter: lets us recognise (and remove) the one wrapping ours. */
@Mixin(value = WorldMapHighlighter.class, remap = false)
public interface WorldMapHighlighterAccessor {
    @Accessor("highlighter")
    AbstractHighlighter claimsmap$getHighlighter();
}
