// The canvas's text: a text style's layer, painted by its colour or gradient. The glyphs, their layers and the paint
// are the Effect primitive's (cg_text_coverage); a material painting text otherwise is a ui material on Primitive Effect.
#domain ui
Material { Primitive Effect }
void surface(in CgUiInput i, inout CgUiSurface s) { }
