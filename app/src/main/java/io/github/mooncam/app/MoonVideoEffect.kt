package io.github.mooncam.app

import android.annotation.SuppressLint
import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.DynamicRange
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.processing.OpenGlRenderer
import androidx.camera.core.processing.ShaderProvider
import androidx.camera.core.processing.util.GLUtils
import androidx.core.util.Consumer
import java.util.concurrent.Executor

/** CameraX 1.6.2's EGL helper drives both live surfaces, including the encoder. */
@SuppressLint("RestrictedApi")
internal class MoonVideoEffect(initialFilm: LocalFilmRecipe?, private val onError: (Throwable) -> Unit) :
    SurfaceProcessor {
    private val thread = HandlerThread("moon-video-gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val renderer = OpenGlRenderer()
    private val surfaces = linkedMapOf<SurfaceOutput, Surface>()
    private data class RenderTarget(val output: SurfaceOutput, val surface: Surface, val video: Boolean)
    private var renderTargets = emptyArray<RenderTarget>()
    private var videoWindowStartNs = 0L
    private var videoLastTimestampNs = 0L
    private var videoFrames = 0
    private var videoMaxGapNs = 0L
    private var samplesReported = 0

    private fun rebuildTargets() {
        renderTargets = surfaces.map { (output, surface) ->
            RenderTarget(output, surface, output.targets and CameraEffect.VIDEO_CAPTURE != 0)
        }.sortedByDescending { it.video }.toTypedArray()
        videoWindowStartNs = 0L
        videoLastTimestampNs = 0L
        videoFrames = 0
        videoMaxGapNs = 0L
        samplesReported = 0
        Log.d("MoonVideoEffect", "MOON_VIDEO_GL_TARGETS " + renderTargets.joinToString(",") {
            "${it.output.targets}:${it.output.size.width}x${it.output.size.height}"
        })
    }

    private fun observeEncoderInput(timestampNs: Long) {
        if (timestampNs <= 0L || samplesReported >= 3) return
        if (videoLastTimestampNs == 0L || timestampNs <= videoLastTimestampNs) {
            videoWindowStartNs = timestampNs
            videoFrames = 0
            videoMaxGapNs = 0L
        } else {
            videoFrames++
            videoMaxGapNs = maxOf(videoMaxGapNs, timestampNs - videoLastTimestampNs)
            val elapsedNs = timestampNs - videoWindowStartNs
            if (elapsedNs >= 2_000_000_000L) {
                Log.d("MoonVideoEffect", "MOON_VIDEO_GL_INPUT frames=$videoFrames spanMs=${elapsedNs / 1_000_000L} maxGapMs=${videoMaxGapNs / 1_000_000L}")
                videoWindowStartNs = timestampNs
                videoFrames = 0
                videoMaxGapNs = 0L
                samplesReported++
            }
        }
        videoLastTimestampNs = timestampNs
    }
    private var initialized = false
    private var released = false
    private var inputs = 0
    private var failed = false
    private val incoming = FloatArray(16)
    private val transform = FloatArray(16)
    private var film = initialFilm
    @Volatile var unavailable = false
        private set
    private var grade = -1
    private var tint = -1
    private var uniformsDirty = true

    fun select(film: LocalFilmRecipe?) { handler.post { if (this.film != film) { this.film = film; uniformsDirty = true } } }

    private var intensity = 1f
    fun strength(value: Int) { handler.post { intensity = value.coerceIn(0, 100) / 100f; uniformsDirty = true } }

    private fun setFilmUniforms() {
        val f = film
        val a = if (f == null) 0f else intensity
        GLES20.glUniform3f(grade, 1f + ((f?.saturation ?: 1f) - 1f) * a, 1f + ((f?.contrast ?: 1f) - 1f) * a, 0.085f * a)
        GLES20.glUniform3f(tint, (f?.red ?: 0f) * a / 255f, (f?.green ?: 0f) * a / 255f, (f?.blue ?: 0f) * a / 255f)
    }

    // Target each surface directly. CameraX's default first renders the effect into a
    // shared buffer and then uses a second GL processor to copy that buffer to both sinks.
    val effect = object : CameraEffect(
        PREVIEW or VIDEO_CAPTURE, OUTPUT_OPTION_ONE_FOR_EACH_TARGET, TRANSFORMATION_ARBITRARY,
        executor, this, Consumer { fail(it) }
    ) {}

    private fun fail(error: Throwable) {
        if (!failed && !released) {
            failed = true
            unavailable = true
            onError(error)
        }
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (released || failed) { request.willNotProvideSurface(); return }
        try {
            if (!initialized) {
                val shader = object : ShaderProvider {
                    override fun createFragmentShader(samplerVarName: String, fragCoordsVarName: String) =
                        fragment(samplerVarName, fragCoordsVarName)
                }
                renderer.init(DynamicRange.SDR, mapOf(GLUtils.InputFormat.DEFAULT to shader))
                initialized = true
                renderer.setInputFormat(GLUtils.InputFormat.DEFAULT)
                uniformsDirty = true
                val current = IntArray(1)
                GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, current, 0)
                grade = GLES20.glGetUniformLocation(current[0], "uMoonGrade")
                tint = GLES20.glGetUniformLocation(current[0], "uMoonTint")
                check(grade >= 0 && tint >= 0) { "Film shader uniforms unavailable" }
                surfaces.values.forEach(renderer::registerOutputSurface)
            }
            val texture = SurfaceTexture(renderer.textureName)
            texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val surface = Surface(texture)
            inputs++
            texture.setOnFrameAvailableListener({ frame -> draw(frame) }, handler)
            request.provideSurface(surface, executor) {
                texture.setOnFrameAvailableListener(null)
                surface.release()
                texture.release()
                inputs--
                finishIfIdle()
            }
        } catch (error: RuntimeException) {
            request.willNotProvideSurface()
            fail(error)
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        if (released || failed) { output.close(); return }
        try {
            val surface = output.getSurface(executor) {
                surfaces.remove(output)?.let {
                    if (initialized) renderer.unregisterOutputSurface(it)
                    rebuildTargets()
                }
                output.close()
            }
            surfaces[output] = surface
            if (initialized) renderer.registerOutputSurface(surface)
            rebuildTargets()
        } catch (error: RuntimeException) {
            output.close()
            fail(error)
        }
    }

    private fun draw(texture: SurfaceTexture) {
        if (released || failed) return
        try {
            texture.updateTexImage()
            texture.getTransformMatrix(incoming)
            if (uniformsDirty) { setFilmUniforms(); uniformsDirty = false }
            val timestamp = texture.timestamp
            val targets = renderTargets
            if (targets.isNotEmpty() && targets[0].video) observeEncoderInput(timestamp)
            // Submit to the encoder before a potentially blocked preview swap; never skip
            // an encoder frame or alter camera timestamps.
            for (target in targets) {
                target.output.updateTransformMatrix(transform, incoming)
                renderer.render(timestamp, transform, target.surface)
            }
        } catch (error: RuntimeException) { fail(error) }
    }

    fun close() { handler.post { released = true; finishIfIdle() } }

    private fun finishIfIdle() {
        if (!released || inputs != 0) return
        surfaces.keys.toList().forEach { it.close() }
        surfaces.clear()
        renderTargets = emptyArray()
        if (initialized) {
            renderer.release()
            initialized = false
        }
        thread.quitSafely()
    }

    private fun fragment(s: String, uv: String) = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        uniform samplerExternalOES $s;
        uniform float uAlphaScale;
        uniform vec3 uMoonGrade;
        uniform vec3 uMoonTint;
        varying vec2 $uv;
        void main() {
            vec4 raw = texture2D($s, $uv);
            float luma = dot(raw.rgb, vec3(0.2126, 0.7152, 0.0722));
            vec3 rgb = (mix(vec3(luma), raw.rgb, uMoonGrade.x) - 0.5) * uMoonGrade.y + 0.5 + uMoonTint;
            vec2 radius = $uv - vec2(0.5);
            float shade = smoothstep(0.11, 0.5, dot(radius,radius)) * uMoonGrade.z;
            gl_FragColor = vec4(clamp(rgb * (1.0 - shade), 0.0, 1.0), raw.a * uAlphaScale);
        }
    """.trimIndent()
}
