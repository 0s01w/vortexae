package com.vortexae.editor.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vortexae.editor.media.CustomShaderMeta
import com.vortexae.editor.media.ShaderCompiler
import com.vortexae.editor.media.ShaderLint
import com.vortexae.editor.media.ShaderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Custom GLSL shader editor: write/paste code, live compile-check with
 * diagnostics, import/export .glsl (+ .json metadata), save to the local
 * shader library. Broken shaders never crash preview (compositor fallback).
 */
@Composable
fun ShaderEditorDialog(
    shaderStore: ShaderStore,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("my-effect") }
    var code by remember { mutableStateOf(ShaderLint.TEMPLATE) }
    var diagnostics by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var savedNames: List<String> by remember { mutableStateOf(shaderStore.listNames()) }

    // Live compile-check, debounced.
    LaunchedEffect(code) {
        delay(700)
        checking = true
        val result = withContext(Dispatchers.Default) {
            ShaderCompiler.checkCompile(code)
        }
        diagnostics = result
        checking = false
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (text != null) {
                // .json import: {"name":..., "code": "..."} or raw GLSL.
                if (text.trimStart().startsWith("{")) {
                    val codeMatch = Regex("\"code\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                        .find(text)
                    val nameMatch = Regex("\"name\"\\s*:\\s*\"([^\"]*)\"").find(text)
                    if (codeMatch != null) {
                        code = unescapeJson(codeMatch.groupValues[1])
                        nameMatch?.groupValues?.get(1)?.let { name = it }
                    } else {
                        diagnostics = "JSON file mein \"code\" field nahi mila"
                    }
                } else {
                    code = text
                }
            }
        }
    }

    var exportKind by remember { mutableStateOf("glsl") }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        val content = if (exportKind == "json") {
                            "{\"name\": \"" + escapeJson(name) +
                                "\", \"format\": \"vortexae-shader-1\", \"code\": \"" +
                                escapeJson(code) + "\"}"
                        } else {
                            code
                        }
                        out.write(content.toByteArray())
                    }
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(EditorColors.Background)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Custom Shader Editor",
                        color = EditorColors.TextPrimary, fontSize = 17.sp,
                    )
                    Text(
                        "GLSL fragment • u_texture, u_resolution, u_time, u_params[8]",
                        color = EditorColors.TextMuted, fontSize = 11.sp,
                    )
                }
                TransportButton("✕ Close") { onDismiss() }
            }
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Shader name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.padding(horizontal = 4.dp))
                TransportButton("⬇ Import") {
                    importLauncher.launch(arrayOf("*/*"))
                }
                Spacer(Modifier.padding(horizontal = 3.dp))
                TransportButton("⬆ .glsl") {
                    exportKind = "glsl"
                    exportLauncher.launch("$name.glsl")
                }
                Spacer(Modifier.padding(horizontal = 3.dp))
                TransportButton("⬆ .json") {
                    exportKind = "json"
                    exportLauncher.launch("$name.json")
                }
            }

            if (savedNames.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row {
                    Text(
                        "Library: ", color = EditorColors.TextMuted, fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    for (saved in savedNames.take(6)) {
                        TransportButton(saved) {
                            shaderStore.loadCode(saved)?.let {
                                code = it
                                name = saved
                            }
                        }
                        Spacer(Modifier.padding(horizontal = 3.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                modifier = Modifier.fillMaxWidth().weight(1f),
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = EditorColors.TextPrimary,
                ),
                label = { Text("Fragment shader (paste bhi kar sakte ho)") },
            )
            Spacer(Modifier.height(8.dp))

            val diag = diagnostics
            Text(
                when {
                    checking -> "Compiling…"
                    diag == null -> "✓ Shader compiles — preview mein live lagega"
                    else -> "⚠ Compile error (preview fallback: effect skip hoga)\n$diag"
                },
                color = when {
                    checking -> EditorColors.TextMuted
                    diag == null -> Color(0xFF2ED573)
                    else -> Color(0xFFFF6B6B)
                },
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Row {
                TransportButton("Template reset") { code = ShaderLint.TEMPLATE }
                Spacer(Modifier.weight(1f))
                TransportButton("💾 Save shader") {
                    shaderStore.save(
                        name, code,
                        CustomShaderMeta(name = name),
                    )
                    savedNames = shaderStore.listNames()
                    onSaved(name)
                }
            }
        }
    }
}

private fun escapeJson(text: String): String = buildString {
    for (ch in text) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
}

private fun unescapeJson(text: String): String {
    val sb = StringBuilder()
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\\' && i + 1 < text.length) {
            when (text[i + 1]) {
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                '"' -> sb.append('"')
                '\\' -> sb.append('\\')
                '/' -> sb.append('/')
                else -> sb.append(text[i + 1])
            }
            i += 2
        } else {
            sb.append(ch)
            i++
        }
    }
    return sb.toString()
}
