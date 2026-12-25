package st.monochrome.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import kotlinx.coroutines.launch

private object Highlight : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = HighlightNode(interactionSource)
    override fun hashCode() = 7
    override fun equals(other: Any?) = other === this
}

private class HighlightNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val shown = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect {
                when (it) {
                    is PressInteraction.Press -> launch { shown.animateTo(1f, tween(60)) }
                    is PressInteraction.Release, is PressInteraction.Cancel -> launch {
                        if (it is PressInteraction.Release) shown.animateTo(1f, tween(40))
                        shown.animateTo(0f, tween(220))
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        if (shown.value > 0f) drawRect(currentValueOf(LocalContentColor).copy(alpha = 0.1f * shown.value))
        drawContent()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Quiet(content: @Composable () -> Unit) = CompositionLocalProvider(LocalRippleConfiguration provides null, LocalIndication provides Highlight, content = content)
