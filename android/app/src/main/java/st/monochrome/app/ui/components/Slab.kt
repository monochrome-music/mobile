package st.monochrome.app.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.toArgb
import android.graphics.RenderEffect as AndroidRenderEffect

private const val SLAB = """
uniform shader content;
uniform float2 size;
uniform float2 mid;
uniform float2 reach;
uniform float corner;
uniform float2 bud;
uniform float budRound;
uniform float merge;
uniform float dp;
uniform float pale;
uniform float2 cover;
layout(color) uniform half4 tint;

float carry(float slope, float height, float index) {
    float incidence = atan(slope);
    return height * tan(incidence - asin(sin(incidence) / index));
}

half4 main(float2 at) {
    float2 from = at - mid;
    float2 edge = abs(from) - reach + corner;
    float2 out1 = max(edge, 0.0);
    float far1 = length(out1);
    float d = far1 + min(max(edge.x, edge.y), 0.0) - corner;
    float2 way = float2(from.x < 0.0 ? -1.0 : 1.0, from.y < 0.0 ? -1.0 : 1.0);
    float2 n = far1 > 0.001 ? way * out1 / far1 : (edge.x > edge.y ? float2(way.x, 0.0) : float2(0.0, way.y));
    if (budRound > 0.5) {
        float2 away = at - bud;
        float far2 = length(away);
        float d2 = far2 - budRound;
        float2 n2 = far2 > 0.001 ? away / far2 : float2(0.0, -1.0);
        float h = clamp(0.5 + 0.5 * (d2 - d) / max(merge, 0.001), 0.0, 1.0);
        d = mix(d2, d, h) - merge * h * (1.0 - h);
        n = mix(n2, n, h);
        n = n / max(length(n), 0.001);
    }
    float depth = -d;
    float inside = clamp(depth + 0.5, 0.0, 1.0);
    if (inside <= 0.0) return half4(0.0);
    float u = 1.0 - clamp(depth / (20.0 * dp), 0.004, 1.0);
    float body = max(1.0 - u * u * u * u, 0.0001);
    float height = 26.0 * dp * (0.6 + 0.4 * pow(body, 0.25));
    float slope = u * u * u / pow(body, 0.75);
    float2 low = float2(0.5);
    float2 high = size - 0.5;
    half3 seen = half3(
        content.eval(clamp(at - n * carry(slope, height, 1.47), low, high)).r,
        content.eval(clamp(at - n * carry(slope, height, 1.50), low, high)).g,
        content.eval(clamp(at - n * carry(slope, height, 1.53), low, high)).b);
    float bright = dot(float3(seen), float3(0.2126, 0.7152, 0.0722));
    seen = clamp(mix(half3(bright), seen, half(1.3)), 0.0, 1.0);
    float clash = pale > 0.5 ? 1.0 - bright : bright;
    seen = mix(seen, tint.rgb, half(mix(cover.x, cover.y, smoothstep(0.15, 0.85, clash))));
    float line = smoothstep(0.0, 0.5 * dp, depth) * (1.0 - smoothstep(0.7 * dp, 1.7 * dp, depth));
    float facing = 0.22 + 0.78 * n.y * n.y;
    seen += half3(line * facing * (pale > 0.5 ? 0.3 : 0.17));
    if (pale > 0.5) seen -= half3((1.0 - smoothstep(0.0, dp, depth)) * 0.16);
    return half4(clamp(seen, 0.0, 1.0), 1.0) * half(inside);
}
"""

internal interface Slab {
    fun effect(size: Size, density: Float, panel: Rect, corner: Float, bud: Offset, budRound: Float, merge: Float, tint: Color, light: Boolean, deep: Boolean): RenderEffect
}

private val shared: Slab? by lazy(LazyThreadSafetyMode.NONE) { if (Build.VERSION.SDK_INT >= 33) runCatching { ShaderSlab() }.getOrNull() else null }

internal fun slab(): Slab? = shared

@RequiresApi(33)
private class ShaderSlab : Slab {
    private val shader = RuntimeShader(SLAB)

    override fun effect(size: Size, density: Float, panel: Rect, corner: Float, bud: Offset, budRound: Float, merge: Float, tint: Color, light: Boolean, deep: Boolean): RenderEffect {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("mid", panel.center.x, panel.center.y)
        shader.setFloatUniform("reach", panel.width / 2, panel.height / 2)
        shader.setFloatUniform("corner", minOf(corner, panel.minDimension / 2))
        shader.setFloatUniform("bud", bud.x, bud.y)
        shader.setFloatUniform("budRound", budRound)
        shader.setFloatUniform("merge", merge)
        shader.setFloatUniform("dp", density)
        shader.setFloatUniform("pale", if (light) 1f else 0f)
        shader.setFloatUniform("cover", if (deep) 0.78f else 0.65f, if (deep) 0.92f else 0.8f)
        shader.setColorUniform("tint", tint.toArgb())
        val blur = 14.5f * density
        return AndroidRenderEffect.createChainEffect(
            AndroidRenderEffect.createRuntimeShaderEffect(shader, "content"),
            AndroidRenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP),
        ).asComposeRenderEffect()
    }
}
