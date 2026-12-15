package com.vortexae.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.editor.model.BuiltInLayerPresets
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EffectCatalog
import com.vortexae.editor.model.EffectInstance
import com.vortexae.editor.model.LayerPreset

/**
 * Effects stack + layer presets for the selected clip.
 * Callbacks for LUT/shader picking are handled by the shell (SAF).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EffectsPanel(
    clip: Clip,
    lutNames: List<String>,
    shaderNames: List<String>,
    onClipChange: (Clip) -> Unit,
    onImportLut: () -> Unit,
    onExportLut: () -> Unit,
    onOpenShaderEditor: () -> Unit,
    onSaveLayerPreset: (LayerPreset) -> Unit,
    userLayerPresets: List<LayerPreset>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text("Add VFX (GPU, offline)", color = EditorColors.TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        ) {
            EffectCatalog.ALL.forEach { def ->
                TransportButton("+ ${def.label}") {
                    onClipChange(clip.copy(effects = clip.effects + def.defaultInstance()))
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (clip.effects.isEmpty()) {
            Text(
                "Is clip par koi effect nahi. Upar se add karo.",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
        }
        clip.effects.forEach { effect ->
            EffectRow(
                clip = clip,
                effect = effect,
                lutNames = lutNames,
                shaderNames = shaderNames,
                onClipChange = onClipChange,
                onImportLut = onImportLut,
                onExportLut = onExportLut,
                onOpenShaderEditor = onOpenShaderEditor,
            )
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(6.dp))
        Text(
            "Layer Presets (motion + effects, duration ke hisaab se scale)",
            color = EditorColors.TextSecondary, fontSize = 12.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        ) {
            (BuiltInLayerPresets.ALL + userLayerPresets).forEach { preset ->
                TransportButton("✦ ${preset.name}") {
                    onClipChange(preset.applyTo(clip))
                }
            }
            TransportButton("💾 Save as preset") {
                onSaveLayerPreset(
                    LayerPreset.fromClip(
                        id = "user-${System.currentTimeMillis()}",
                        name = "${clip.name} preset",
                        clip = clip,
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EffectRow(
    clip: Clip,
    effect: EffectInstance,
    lutNames: List<String>,
    shaderNames: List<String>,
    onClipChange: (Clip) -> Unit,
    onImportLut: () -> Unit,
    onExportLut: () -> Unit,
    onOpenShaderEditor: () -> Unit,
) {
    val def = EffectCatalog.byType(effect.type) ?: return
    fun update(updated: EffectInstance) {
        onClipChange(
            clip.copy(
                effects = clip.effects.map {
                    if (it.id == effect.id) updated else it
                }
            )
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(7.dp))
            .background(EditorColors.PanelRaised)
            .border(1.dp, EditorColors.Border, RoundedCornerShape(7.dp))
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                def.label, color = EditorColors.TextPrimary, fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            TransportButton(if (effect.enabled) "👁 On" else "Off") {
                update(effect.copy(enabled = !effect.enabled))
            }
            Spacer(Modifier.padding(horizontal = 3.dp))
            TransportButton("🗑") {
                onClipChange(
                    clip.copy(effects = clip.effects.filter { it.id != effect.id })
                )
            }
        }

        if (def.needsLut) {
            Spacer(Modifier.height(6.dp))
            Text(
                "LUT: ${effect.stringParam ?: "none selected"}",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
            FlowRow(
                horizontalArrangement =
                    androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                verticalArrangement =
                    androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
            ) {
                lutNames.forEach { name ->
                    TransportButton(name) {
                        update(effect.copy(stringParam = name))
                    }
                }
                TransportButton("⬇ Import .cube") { onImportLut() }
                TransportButton("⬆ Export .cube") { onExportLut() }
            }
        }
        if (def.needsCustomShader) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Shader: ${effect.stringParam ?: "none selected"}",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
            FlowRow(
                horizontalArrangement =
                    androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                verticalArrangement =
                    androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
            ) {
                shaderNames.forEach { name ->
                    TransportButton(name) {
                        update(effect.copy(stringParam = name))
                    }
                }
                TransportButton("✎ Shader Editor") { onOpenShaderEditor() }
            }
        }

        def.params.forEach { param ->
            val value = effect.params[param.key] ?: param.default
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    param.label, color = EditorColors.TextSecondary,
                    fontSize = 11.sp, modifier = Modifier.weight(1f),
                )
                Text("%.3f".format(value), color = EditorColors.TextPrimary, fontSize = 11.sp)
            }
            Slider(
                value = value,
                onValueChange = { newValue ->
                    update(
                        effect.copy(
                            params = effect.params + (param.key to newValue)
                        )
                    )
                },
                valueRange = param.min..param.max,
            )
        }
    }
}
