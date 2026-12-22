package st.monochrome.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import st.monochrome.app.R
import st.monochrome.app.data.CoverArt
import st.monochrome.app.data.CoverTarget
import st.monochrome.app.ui.components.MenuRow
import st.monochrome.core.CoverKind

@Composable
fun CoverHost() {
    val mono = LocalMono.current
    val covers = mono.container.covers
    val request by covers.request.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf(CoverKind.TRACK) }
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    var original by rememberSaveable { mutableStateOf<String?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { image ->
        val target = id?.let { CoverTarget(kind, it, original) }
        id = null
        if (image == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = covers.save(target, image)
            mono.toast(mono.str(if (saved) R.string.cover_changed else R.string.cover_failed))
        }
    }

    LaunchedEffect(request) {
        val target = request ?: return@LaunchedEffect
        covers.request.value = null
        kind = target.kind
        id = target.id
        original = target.original
        runCatching { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { mono.toast(mono.str(R.string.cover_failed)) }
    }
}

@Composable
fun CoverRows(target: CoverTarget, onDismiss: () -> Unit) {
    val mono = LocalMono.current
    val covers = mono.container.covers
    MenuRow(Icons.Rounded.Image, stringResource(R.string.cover_change)) {
        covers.request.value = target
        onDismiss()
    }
    if (CoverArt.isCustom(target.kind, target.id)) MenuRow(Icons.Rounded.HideImage, stringResource(R.string.cover_reset)) {
        covers.reset(target)
        mono.toast(mono.str(R.string.cover_restored))
        onDismiss()
    }
}
