package com.voxelport.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen editor for one text file. A full-screen dialog, so the bottom tabs are covered and cannot switch screens
 * away from unsaved changes.
 */
@Composable
fun TextEditorScreen(opened: TextFile.Doc, serverAlive: Boolean, onClose: () -> Unit) {
    var doc by remember { mutableStateOf(opened) }
    var text by remember { mutableStateOf(opened.text) }
    var msg by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var askDiscard by remember { mutableStateOf(false) }
    var askOverwrite by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dirty = text != doc.text

    fun close() { if (dirty) askDiscard = true else onClose() }

    fun save(overwrite: Boolean = false) {
        val now = text
        saving = true
        scope.launch {
            when (val r = withContext(Dispatchers.IO) { TextFile.save(doc, now, overwrite) }) {
                is TextFile.Saved.Done -> {
                    doc = r.doc
                    msg = if (serverAlive) t("Saved. Restart the server to apply it.") else t("Saved.")
                }
                TextFile.Saved.Changed -> askOverwrite = true
                is TextFile.Saved.Failed -> msg = t("Couldn't save: {detail}", "detail" to r.detail)
            }
            saving = false
        }
    }

    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        Column(Modifier.fillMaxSize().background(VP.Paper).systemBarsPadding().imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(doc.file.name, color = VP.Ink, fontWeight = FontWeight.Black, fontSize = 18.sp, maxLines = 2, modifier = Modifier.weight(1f))
                TextButton({ close() }) { Text("Close") }
                TextButton({ save() }, enabled = dirty && !saving) { Text("Save", color = if (dirty) VP.Grass else VP.Muted, fontWeight = FontWeight.Black) }
            }
            if (serverAlive) Text("The server is running. Changes apply after a restart, and the server may overwrite some files.", color = VP.Muted, fontSize = 12.sp)
            if (msg.isNotEmpty()) Text(msg, color = VP.Ink, fontSize = 13.sp)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; msg = "" },
                modifier = Modifier.fillMaxWidth().weight(1f),
                textStyle = TextStyle(color = VP.Ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            )
        }

        if (askDiscard) {
            AlertDialog(
                onDismissRequest = { askDiscard = false },
                title = { Text("Discard changes?") },
                text = { Text("Your changes to this file have not been saved.") },
                confirmButton = { TextButton({ askDiscard = false; onClose() }) { Text("Discard", color = VP.Red) } },
                dismissButton = { TextButton({ askDiscard = false }) { Text("Keep editing") } },
            )
        }
        if (askOverwrite) {
            AlertDialog(
                onDismissRequest = { askOverwrite = false },
                title = { Text("The file has changed") },
                text = { Text("Something else, usually the running server, wrote this file after you opened it. Saving replaces that version with yours.") },
                confirmButton = { TextButton({ askOverwrite = false; save(overwrite = true) }) { Text("Save mine", color = VP.Red) } },
                dismissButton = { TextButton({ askOverwrite = false }) { Text("Cancel") } },
            )
        }
    }
}
