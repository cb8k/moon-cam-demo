package io.github.mooncam.app

import io.github.mooncam.app.MoonImageDecoder as ImageDecoder

import android.Manifest
import android.animation.AnimatorInflater
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.display.DisplayManager
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.mooncam.app.databinding.ActivityMainBinding
import java.io.File
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@ExperimentalCamera2Interop
class MainActivity : AppCompatActivity(), SensorEventListener {
    private enum class LensMode { ULTRA_WIDE, WIDE, DETAIL_ZOOM, CUSTOM }
    private enum class HapticCue {
        TAP,
        SELECT,
        TICK,
        TOGGLE_ON,
        TOGGLE_OFF,
        CONFIRM,
        REJECT,
        FOCUS,
        LOCK,
        GESTURE_START,
        GESTURE_END,
        SHUTTER
    }

    private companion object {
        const val CAMERA_LOG_TAG = "MoonCam"
        const val SHUTTER_BUSY_CAP_MS = 12_000L
        const val PHOTO_MIN_FREE_BYTES = 20L * 1024 * 1024
        const val VIDEO_MIN_FREE_BYTES = 50L * 1024 * 1024
        const val FOCUS_METERING_SIZE = 0.12f
        const val EXPOSURE_METERING_SIZE = 0.35f
        const val NIGHT_ENTER_LUX = 24f
        const val NIGHT_EXIT_LUX = 70f
        const val NIGHT_SWITCH_DELAY_MS = 1_300L
        const val NIGHT_SWITCH_COOLDOWN_MS = 4_000L
        const val PREVIEW_RECOVERY_DELAY_MS = 3_500L
        const val CAMERA_ERROR_RECOVERY_DELAY_MS = 350L
        const val MAX_PREVIEW_RECOVERY_ATTEMPTS = 2
        const val CAMERA_PREFERENCES = MoonUpgradeCompat.CAMERA_PREFS
        const val KEY_AUTO_DEVELOP = "auto_develop"
        const val BATCH_LIMIT = 12
        const val KEY_DEVICE_TUNING = "device_tuning"
        const val KEY_ORIGINAL_CAPTURE = "original_capture_profile"
        const val SHOW_SETTINGS = "reopen_settings"
        const val TILE_PAGE_SIZE = 72
        const val KEY_GRID_ENABLED = "grid_enabled"
        const val KEY_PHOTO_LOOK = "photo_look"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var keyStore: SecureApiKeyStore
    private lateinit var gradePresets: GradePresetStore
    private lateinit var gradeDialogs: GradePresetDialogs
    private val imageProfiles by lazy { openMoonApiProfiles(this) }
    private val profileProbeExecutor = Executors.newSingleThreadExecutor()
    private var settingsProfile: MoonApiProfile? = null
    private var settingsProvider = ImageProvider.LOCAL
    private var settingsModel: String? = null
    private val pendingProfileProbes = mutableSetOf<String>()

    private var cachedImageProfile: MoonApiProfile? = null
    private var cachedImageProvider: ImageProvider? = null

    private fun syncActiveImageProfile() {
        cachedImageProfile = runCatching { imageProfiles.active() }.getOrNull()
        cachedImageProvider = runCatching { imageProfiles.ticketForActive()?.let(imageProfiles::claim)?.ticket?.provider }.getOrNull()
    }
    private fun activeImageProfile() = cachedImageProfile
    private fun selectedImageProvider() = activeImageProfile()?.draft?.provider ?: ImageProvider.LOCAL
    // Official cloud mode needs no API profile; SEEDREAM stands in for display/quality plumbing,
    // the actual model+resolution live in MoonCloud and are stamped onto each job.
    private fun editingProvider() = cachedImageProvider
        ?: if (MoonCloud.enabled(this)) ImageProvider.SEEDREAM else null
    private fun imageConfigRevision(provider: ImageProvider): String =
        activeImageProfile()?.takeIf { it.draft.provider == provider }?.version.orEmpty()
    private fun activeImageQuality(provider: ImageProvider, requested: PhotoQuality = photoQuality): PhotoQuality {
        val model = activeImageModel(provider)
        return requested.takeIf { provider.editModel(it) == model }
            ?: PhotoQuality.entries.firstOrNull { provider.editModel(it) == model } ?: requested
    }
    private fun activeImageModel(provider: ImageProvider): String =
        activeImageProfile()?.takeIf { it.draft.provider == provider }?.draft?.model.orEmpty()
    private lateinit var budgetStore: MonthlyBudgetStore
    private lateinit var generationStore: GenerationStore
    private lateinit var importLinkStore: ImportLinkStore
    private lateinit var recipeCovers: RecipeCoverStore
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var galleryExecutor: ExecutorService
    private lateinit var importExecutor: ExecutorService
    // 导入原图已拷贝的 pending 文件，确认冲洗时复用，避免同一图全量拷贝两次。
    private var pendingImportCopy: Pair<Uri, File>? = null
    // 多帧合并/虚化等慢活走独立队列，永远不堵保存原片的 cameraExecutor。
    private val qualityExecutor = Executors.newSingleThreadExecutor()
    private var shutterBusySinceMs = 0L
    private lateinit var previews: PhotoPreviewLoader
    private val filmExecutor = Executors.newSingleThreadExecutor()
    private var captureFilm: LocalFilmRecipe? = null
    private val pendingFilmSaves = java.util.concurrent.atomic.AtomicInteger()
    private var timelineLimit = TILE_PAGE_SIZE
    private var libraryRequest = 0L
    private var rollItems: List<ViewerItem> = emptyList()
    private var sourceLinks: Map<String, String> = emptyMap()
    private var resultDetails: Map<String, ImportLinkStore.ResultDetails> = emptyMap()
    private var cachedRollGroups: List<RollGroup<ViewerItem>>? = null
    private var rollSelecting = false
    // 相册长按多选（Moon 按组、录像按 Uri），与连拍挑选互斥。
    private var albumSelecting = false
    private val albumSelectedGroups = linkedSetOf<String>()
    private var videoSelecting = false
    private val videoSelectedUris = linkedSetOf<Uri>()
    private var videoRows: List<VideoTile> = emptyList()
    private var videoGridAdapter: android.widget.BaseAdapter? = null
    private var deviceGalleryExitSelection: (() -> Boolean)? = null
    private var rollFilter = RollFilter(RollFilter.Kind.ALL)
    private var cachedProjection: Pair<RollFilter, List<RollGroup<ViewerItem>>>? = null
    private val knownRecipeCategories = GradePresetStore.BUILT_INS.associate { it.recipe.title to it.recipe.category } +
        PhotoLook.entries.map { GradePresetStore.cameraRecipe(it) }.associate { it.title to it.category }
    // Concurrent manual prepares are allowed (queueing another photo while
    // one is being copied); only the same photo+recipe in flight is a repeat.
    private var preparingManualCount = 0
    private val preparingManualKeys = mutableSetOf<String>()
    private var directCapture = false
    private var videoMode = false
    private var toolsMode = false
    private var toolsPanel: MoonToolsPanel? = null
    private var fillLightView: MoonFillLightView? = null
    private var savedBrightness = -2f
    private var videoCapture: androidx.camera.video.VideoCapture<androidx.camera.video.Recorder>? = null
    private var videoEffect: MoonVideoEffect? = null
    private var recording: androidx.camera.video.Recording? = null
    private var recordingStopping = false
    private var silentNextVideo = false
    private var cuePending = false
    private var cueTicket = 0
    private val cameraSoundsDelegate = lazy { runCatching { MoonCameraSounds(applicationContext) }.getOrNull() }
    private val cameraSounds by cameraSoundsDelegate
    private fun retroSoundsEnabled() = framePrefs.getBoolean("moon_retro_sounds", true)
    private fun usesCameraSounds() = retroChrome || MoonCameraSounds.required()
    private var awaitingAudioPermission = false
    private var videoFilm: LocalFilmRecipe? = null
    private var drawerOpen = false
    private var directorDrawerDragPreview = false
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        awaitingAudioPermission = false
        if (!granted && isCameraViewVisible() && videoMode) {
            AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "录像需要麦克风"))
                .setMessage(MoonI18n.tr(this, "未开始录制。允许麦克风后可录制有声视频，也可以只录这一次静音。"))
                .setPositiveButton(MoonI18n.tr(this, "本次静音")) { _, _ ->
                    silentNextVideo = true
                    renderCameraChrome()
                    toggleVideoRecording()
                }.setNegativeButton(MoonI18n.tr(this, "取消"), null).showMoonConfirmation(this, forceModern = settingsOpen)
        } else if (granted && isCameraViewVisible() && videoMode) {
            showMoonNotice(MoonI18n.tr(this, "麦克风已开启，点录制开始"), Toast.LENGTH_SHORT)
        }
    }
    private var retroChrome = false
    private var usesLandscapeControlRail = false
    private var compactRetroDock = false
    private var retroBody = RetroCameraBody.FILM_35
    private var recordStartPendingUntil = 0L
    private val recordingWaitExpired = Runnable {
        if (recordStartPendingUntil != 0L) {
            clearPendingRecordingStart()
            if (isAppResumed && isCameraViewVisible() && videoMode) {
                showMoonNotice(MoonI18n.tr(this, "录像预览未就绪，请再点一次录制"), Toast.LENGTH_SHORT)
            }
        }
    }

    private fun clearPendingRecordingStart() {
        recordStartPendingUntil = 0L
        binding.root.removeCallbacks(recordingWaitExpired)
    }

    private fun queueRecordingStart() {
        recordStartPendingUntil = SystemClock.elapsedRealtime() + 4_500L
        binding.root.removeCallbacks(recordingWaitExpired)
        binding.root.postDelayed(recordingWaitExpired, 4_500L)
        Log.d(CAMERA_LOG_TAG, "Recording requested before preview ready")
        showMoonNotice(MoonI18n.tr(this, "录像预览准备中，再点一次可取消"), Toast.LENGTH_SHORT)
    }

    private fun consumePendingRecordingStart(bound: Camera) {
        val deadline = recordStartPendingUntil
        if (deadline == 0L || deadline <= SystemClock.elapsedRealtime() || !isAppResumed ||
            !isCameraViewVisible() || camera !== bound || !videoMode || !cameraStreamReady ||
            videoCapture == null || drawerOpen || recordingStopping || awaitingAudioPermission
        ) return
        clearPendingRecordingStart()
        Log.d(CAMERA_LOG_TAG, "Applying queued recording request")
        toggleVideoRecording()
    }
    private var retroRecordingStarted = false
    private val retroShell by lazy {
        MoonCameraShell(this).also { shell ->
            binding.retroFaceHost.addView(shell, FrameLayout.LayoutParams(-1, -1))
            shell.openProfiles = ::showRetroProfiles
        }
    }
    private fun retroFilm(video: Boolean): LocalFilmRecipe? =
        retroBody.recipe(video, framePrefs.getString(retroBody.overrideKey(video), null))

    private fun photoFilm() = if (retroChrome) retroFilm(video = false) else captureFilm
    private fun activeVideoFilm() = if (retroChrome) retroFilm(video = true) else videoFilm

    private fun retroStrengthKey(video: Boolean = videoMode) =
        "retro_strength_${retroBody.name}_${if(video) "video" else "photo"}"

    private fun cameraFilmStrength(): Int = if (retroChrome)
        framePrefs.getInt(retroStrengthKey(),framePrefs.getInt("retro_strength_${retroBody.name}",88)).coerceIn(0,100)
    else LocalFilmStrength.read(this)

    private fun rememberCameraFilmStrength(strength: Int) {
        if (retroChrome) framePrefs.edit().putInt(retroStrengthKey(),strength.coerceIn(0,100)).apply()
        else LocalFilmStrength.write(this, strength)
    }

    private fun rememberCameraFilm(video: Boolean, film: LocalFilmRecipe?) {
        val editor = framePrefs.edit()
        if (retroChrome) {
            val key = retroBody.overrideKey(video)
            if (film == retroBody.recipe(video, null)) editor.remove(key)
            else editor.putString(key, film?.name ?: RetroCameraBody.ORIGINAL)
        } else if (video) {
            videoFilm = film
            editor.putString("moon20_video_film", film?.name)
        } else {
            captureFilm = film
            editor.putString("capture_local_film", film?.name)
        }
        editor.apply()
    }

    private fun updateFilmForCamera(previousVideoFilm: LocalFilmRecipe?) {
        if (!videoMode) {
            applyStillPreviewLook()
            return
        }
        val next = activeVideoFilm()
        if (!isCameraViewVisible() || camera == null || settingsOpen || recording != null) return
        val effect = videoEffect
        effect?.strength(cameraFilmStrength())
        if (previousVideoFilm == next && (next == null) == (effect == null)) return
        if ((next == null) == (effect == null)) effect?.select(next)
        else {
            holdLivePreview()
            cameraStreamReady = false
            resumeCameraSession(rebind = true)
        }
    }

    private fun chooseRetroBody(body: RetroCameraBody) {
        if (body !in RetroCameraBody.releaseBodies || shutterGate.busy || recording != null || recordingStopping || cuePending) return
        val wasVideoFilm = activeVideoFilm()
        if (body == retroBody) return
        val info = camera?.cameraInfo
        val beforeVideo = if(videoMode && retroChrome && info!=null) preferredVideoEntries(info) else null
        val changingRetroAspect = !videoMode && retroChrome &&
            abs(retroPhotoRatio(body) - retroPhotoRatio()) > .01f
        // A body change can change the crop just like the explicit aspect selector.
        // Do not mutate an in-flight aspect transition or expose the old stretched buffer.
        if (changingRetroAspect && camera != null && !cameraStreamReady) return
        val rebindRetroAspect = changingRetroAspect && beginStillAspectTransition()
        retroBody = body
        captureFilmPreviewStrength = null
        framePrefs.edit().putString("moon_retro_body", body.name).apply()
        updateStillFraming()
        if (settingsUiBuilt) settingsUi.selectedRetroBody(body)
        renderCameraChrome()
        if (rebindRetroAspect) resumeCameraSession(rebind = true)
        else if (retroChrome && !videoMode && isCameraViewVisible()) scheduleStillViewportUpdate()
        if(beforeVideo!=null && info!=null && beforeVideo!=preferredVideoEntries(info)) {
            holdLivePreview()
            resumeCameraSession(rebind=true)
        } else updateFilmForCamera(wasVideoFilm)
        refreshCameraSettingLabels()
        refreshGradeLabels()
        showMoonNotice(
            if (retroChrome) "${body.nameZh} · ${body.stillRecipe.label}"
            else "已选${body.nameZh}，进入复古取景时应用"
        )
    }

    private fun retroPhotoRatio(body: RetroCameraBody = retroBody): Float =
        framePrefs.getFloat("retro_frame_${body.name}", when(body) {
            RetroCameraBody.INSTANT -> 1f
            RetroCameraBody.MOVIE_8 -> 16f/9f
            else -> 4f/3f
        })

    private fun setRetroPhotoRatio(next: Float): Boolean {
        if (!retroChrome || videoMode || shutterGate.busy || (camera!=null && !cameraStreamReady)) return false
        if (retroPhotoRatio()==next) return true
        val needsBind = beginStillAspectTransition()
        framePrefs.edit().putFloat("retro_frame_${retroBody.name}",next).apply()
        updateStillFraming()
        updateRetroControls()
        if (needsBind) resumeCameraSession(rebind = true)
        return true
    }

    private fun retroRatio(): Float = if (videoMode) 16f/9f else retroPhotoRatio()

    private fun retroHeaderBottom(): Int = cameraSafe.top + dp(50f).roundToInt()

    private fun retroArea(): Rect {
        val finder = binding.viewfinderContainer
        val gutter = dp(15f).roundToInt()
        val l = max(finder.left, cameraSafe.left) + gutter
        val t = max(finder.top, retroHeaderBottom()) + dp(10f).roundToInt()
        val r = min(finder.right, binding.root.width-cameraSafe.right) - gutter
        val b = min(finder.bottom,binding.root.height-cameraSafe.bottom) -
            dp(RetroFaceGeometry.controlReserveDp(usesLandscapeControlRail,compactRetroDock).toFloat()).roundToInt()
        return Rect(l,t,r,b)
    }

    private fun retroAperture(): Rect? = if (!retroChrome) null
        else retroShell.position(retroArea(),retroRatio()).takeUnless { it.isEmpty }

    private fun updateRetroControls() {
        if (retroChrome) {
            retroShell.bind(retroBody,retroArea(),retroRatio(),retroHeaderBottom(),retroRecordingStarted,
                binding.retroFaceHost.left,binding.retroFaceHost.top,compactRetroDock)
            retroShell.setControlRotation(if (stillControlDegrees.isNaN()) 0f else stillControlDegrees)
        }
    }

    private fun showRetroProfiles() {
        if (!retroChrome || drawerOpen || shutterGate.busy || recording != null || recordingStopping) return
        val palette = MoonRetroMaterial.palette(this)
        val dlg = android.app.Dialog(this)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = MoonRetroMaterial.swatch(this@MainActivity)
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f).roundToInt(),0,dp(12f).roundToInt(),0)
            background = MoonRetroMaterial.metal(dp(10f), palette,0xff303133.toInt())
        }
        fun label(value: String, size: Float = 14f) = TextView(this).apply {
            text = MoonI18n.tr(this, value); textSize = size; setTextColor(palette.ink); gravity = Gravity.CENTER_VERTICAL
        }
        fun chip(value: String, selected: Boolean = false, action: () -> Unit) =
            label(value).apply {
                gravity=Gravity.CENTER; minHeight=dp(48f).roundToInt(); isFocusable=true
                setPadding(dp(9f).roundToInt(),0,dp(9f).roundToInt(),0)
                background=MoonRetroMaterial.plate(dp(12f),selected,palette)
                setOnClickListener { action() }; applyControlTouchMotion(this)
            }
        header.addView(label(MoonI18n.tr(this, "预设"),19f),LinearLayout.LayoutParams(0,dp(52f).roundToInt(),1f))
        header.addView(chip(MoonI18n.tr(this, "完成")) { dlg.dismiss() })
        sheet.addView(header)
        val scroll = ScrollView(this).apply { isFillViewport=false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f).roundToInt(),dp(12f).roundToInt(),dp(16f).roundToInt(),dp(14f).roundToInt())
        }
        scroll.addView(body)
        sheet.addView(scroll,LinearLayout.LayoutParams(-1,-2,1f))
        val strip=android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled=false }
        val row=LinearLayout(this)
        strip.addView(row)
        fun sample(model: RetroCameraBody) {
            val image=ImageView(this).apply {
                adjustViewBounds=true; scaleType=ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.moon_film_sample_scenic)
                contentDescription=MoonI18n.tr(this, "载入本地样片")
            }
            val sampleDialog=AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, model.nameZh) + MoonI18n.tr(this, " · 本地样片")).setView(image)
                .setPositiveButton(MoonI18n.tr(this, "关闭"),null).showMoonConfirmation(this)
            val strength = cameraFilmStrength()
            val film = retroFilm(videoMode)
            filmExecutor.execute {
                val rendered=runCatching {
                    val opt=android.graphics.BitmapFactory.Options().apply { inMutable=true; inSampleSize=2 }
                    android.graphics.BitmapFactory.decodeResource(resources,R.drawable.moon_film_sample_scenic,opt)?.also {
                        if(film!=null) LocalFilmRenderer.apply(it,film,strength,37)
                    }
                }.getOrNull()
                runOnUiThread {
                    if(!sampleDialog.isShowing) { rendered?.recycle(); return@runOnUiThread }
                    if(rendered==null) image.contentDescription=MoonI18n.tr(this, "原始参考图，滤镜样片未载入")
                    else {
                        image.setImageBitmap(rendered)
                        image.contentDescription=MoonI18n.tr(this, model.nameZh) + MoonI18n.tr(this, "，本机滤镜效果")
                    }
                }
            }
        }
        fun refresh() {
            val model=retroBody
            body.removeAllViews()
            val info=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
            val details=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
            details.addView(label("${model.plate} · ${model.nameZh}",17f))
            details.addView(label((if(videoMode) model.videoRecipe else model.stillRecipe).label,13f).apply { setTextColor(palette.muted) })
            info.addView(details,LinearLayout.LayoutParams(0,-2,1f))
            info.addView(chip(MoonI18n.tr(this, "样片")) { sample(model) })
            body.addView(info)
            val options=LinearLayout(this)
            fun option(title:String, callback:()->Unit) {
                options.addView(chip(title,false,callback),LinearLayout.LayoutParams(0,-2,1f).apply {
                    marginEnd=dp(5f).roundToInt()
                    topMargin=dp(12f).roundToInt()
                })
            }
            option("镜头") {
                if (usingFrontCamera) {
                    showMoonNotice(MoonI18n.tr(this, "前置镜头可用变焦范围以取景界面为准"), Toast.LENGTH_SHORT)
                } else {
                    val modes=listOf(LensMode.WIDE,LensMode.ULTRA_WIDE,LensMode.DETAIL_ZOOM).filter {
                        when(it) { LensMode.ULTRA_WIDE -> rearUltraWideAvailable
                            LensMode.DETAIL_ZOOM -> rearDetailZoomAvailable
                            else -> true }
                    }
                    val labels=modes.map { when(it) {
                        LensMode.ULTRA_WIDE -> binding.lensUltraWideButton.text.toString()
                        LensMode.DETAIL_ZOOM -> binding.lensCropButton.text.toString()
                        else -> "1×"
                    } }
                    AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "镜头与焦段")).setItems(labels.toTypedArray()) {_, index -> selectLens(modes[index]) }
                        .setNegativeButton(MoonI18n.tr(this, "取消"),null).showMoonConfirmation(this)
                }
            }
            if(videoMode) option("录像规格") { dlg.dismiss(); showVideoQuality() }
            else option("画幅") {
                val ratios=listOf(4f/3f,1f,16f/9f)
                val i=ratios.indexOf(retroPhotoRatio())
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "照片画幅")).setSingleChoiceItems(arrayOf("4:3","1:1","16:9"),i) { pop,index ->
                    setRetroPhotoRatio(ratios[index])
                    pop.dismiss()
                }.setNegativeButton(MoonI18n.tr(this, "取消"),null).showMoonConfirmation(this)
            }
            if(!videoMode && !directCapture && retroFilm(false)!=null) {
                val dateKey="retro_date_${model.name}"
                val enabled=framePrefs.getBoolean(dateKey,false)
                option(if(enabled) "日期 · 开" else "日期 · 关") {
                    framePrefs.edit().putBoolean(dateKey,!enabled).apply()
                    refresh()
                    if(!enabled) showMoonNotice(MoonI18n.tr(this, "日期只印在滤镜副本，原片不变"),Toast.LENGTH_SHORT)
                }
            }
            body.addView(options)
            body.addView(label(MoonI18n.tr(this, "滤镜强度"),13f).apply { setPadding(0,dp(14f).roundToInt(),0,0) })
            body.addView(android.widget.SeekBar(this).apply {
                max=100; progress=cameraFilmStrength(); contentDescription=MoonI18n.tr(this, "滤镜强度")
                setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar:android.widget.SeekBar,value:Int,fromUser:Boolean) {
                        if(!fromUser)return
                        rememberCameraFilmStrength(value)
                        if(videoMode) videoEffect?.strength(value) else applyStillPreviewLook()
                    }
                    override fun onStartTrackingTouch(bar:android.widget.SeekBar) = Unit
                    override fun onStopTrackingTouch(bar:android.widget.SeekBar) = Unit
                })
            })
            RetroCameraBody.releaseBodies.forEachIndexed { idx, item -> row.getChildAt(idx)?.let { v ->
                v.isSelected=item==model
                v.background=MoonRetroMaterial.plate(dp(10f),item==model,palette)
                v.contentDescription="${item.plate}，" + MoonI18n.tr(this, item.nameZh) + if(item==model) MoonI18n.tr(this, "，已选中") else ""
            } }
        }
        RetroCameraBody.releaseBodies.forEach { model ->
            val option=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; isFocusable=true
                setPadding(dp(5f).roundToInt(),dp(5f).roundToInt(),dp(5f).roundToInt(),dp(5f).roundToInt())
                setOnClickListener { chooseRetroBody(model); refresh() }
                applyControlTouchMotion(this)
            }
            val silhouette=when(model) {
                RetroCameraBody.FILM_35 -> R.drawable.moon137_range
                RetroCameraBody.MOVIE_8 -> R.drawable.moon137_dv
                RetroCameraBody.INSTANT -> R.drawable.moon137_instant
                else -> R.drawable.ic_moon_film_roll
            }
            option.addView(ImageView(this).apply {
                setImageResource(silhouette); scaleType=ImageView.ScaleType.FIT_CENTER
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },LinearLayout.LayoutParams(dp(48f).roundToInt(),dp(30f).roundToInt()))
            option.addView(label(model.plate,12f).apply {
                gravity=Gravity.CENTER; importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            row.addView(option,LinearLayout.LayoutParams(dp(76f).roundToInt(),dp(62f).roundToInt()).apply {
                marginEnd=dp(6f).roundToInt()
            })
        }
        // Keep the strip outside the changing description area so selection never resets scroll.
        sheet.addView(strip,LinearLayout.LayoutParams(-1,-2).apply {
            setMargins(dp(16f).roundToInt(),dp(4f).roundToInt(),dp(16f).roundToInt(),dp(10f).roundToInt())
        })
        refresh()
        val cap=(binding.root.height*.68f).roundToInt().coerceAtLeast(dp(190f).roundToInt())
        val sized=object:FrameLayout(this) {
            override fun onMeasure(w:Int,h:Int) {
                val limit=View.MeasureSpec.getSize(h).takeIf { it>0 }?.let { min(it,cap) } ?: cap
                super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(limit,View.MeasureSpec.AT_MOST))
            }
        }
        sized.addView(sheet,FrameLayout.LayoutParams(-1,-2))
        ViewCompat.setOnApplyWindowInsetsListener(sized) { _, insets ->
            val inset=insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
            sheet.setPadding(inset.left,0,inset.right,inset.bottom); insets
        }
        dlg.setContentView(sized)
        dlg.show()
        dlg.window?.apply {
            WindowCompat.setDecorFitsSystemWindows(this,false)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setDimAmount(.08f)
            setLayout(min(resources.displayMetrics.widthPixels,dp(630f).roundToInt()),-2)
        }
        ViewCompat.requestApplyInsets(sized)
    }

    private fun applyCameraControlInk() {
        val ink = if (retroChrome) MoonRetroMaterial.palette(this).ink else Color.WHITE
        binding.settingsButton.imageTintList = ColorStateList.valueOf(ink)
        binding.shutterFlip.imageTintList = ColorStateList.valueOf(ink)
        binding.shutterFlip.background = if (retroChrome) MoonRetroMaterial.plate(dp(10f),false,MoonRetroMaterial.palette(this))
            else android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        binding.promptQuickButton.imageTintList = ColorStateList.valueOf(ink)
        if (!videoMode) updateQualityButton() else {
            binding.qualityButton.imageTintList = ColorStateList.valueOf(ink)
            binding.qualityButton.setBackgroundColor(Color.TRANSPARENT)
        }
        binding.filterHandle.setTextColor(ink)
        binding.filterHandle.compoundDrawableTintList = ColorStateList.valueOf(ink)
        updateGridButton()
        updateFlashButton()
    }

    private var swipeX = 0f
    private var swipeY = 0f
    private var swipeSingle = true
    private var movingMode = false
    private var gestureOriginMode = 0
    private val selectedSources = linkedSetOf<String>()
    private val timelineRecycler by lazy {
        MoonTimelineRecycler(binding.timelineScroll, previews,
            open = { id -> playHaptic(HapticCue.SELECT); openTimelineItem(id) },
            more = ::loadMoreTimeline,
            selection = { tile -> when {
                albumSelecting -> tile.group in albumSelectedGroups
                rollSelecting -> tile.selectionSource?.let { it in selectedSources }
                else -> null
            } },
            longPress = ::albumLongPress)
    }
    private lateinit var sensorManager: SensorManager
    private lateinit var gestureDetector: GestureDetector
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var resultGestureDetector: GestureDetector
    private lateinit var resultScaleDetector: ScaleGestureDetector
    private lateinit var orientationEventListener: OrientationEventListener

    private var rotationSensor: Sensor? = null
    private var lightSensor: Sensor? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var previewUseCase: Preview? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var cameraInitializationInProgress = false
    private var firstCameraFrameStartedAt: Long? = null
    private var previewRecoveryAttempts = 0
    private var suppressExtensionsForRecovery = false
    private var cameraTargetRotation = Surface.ROTATION_0
    private var sensorTargetRotation: Int? = null
    private lateinit var baseViewConstraints: ConstraintSet
    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (binding.previewView.display?.displayId == displayId) syncDisplayRotation()
        }
    }
    private var minZoomRatio = 1f
    private var maxZoomRatio = 1f
    private var standardRearMinZoomRatio = 1f
    private var standardRearMaxZoomRatio = 1f
    private var rearUltraWideAvailable = false
    private var rearDetailZoomAvailable = false
    private val detectedTuning by lazy { DeviceTuning.detect(Build.MANUFACTURER, Build.BRAND, Build.MODEL) }
    private var deviceTuning = DeviceTuning.GENERIC
    private var manualTuning: DeviceTuning? = null
    private var suspendDeviceSizes = false
    private var activeDeviceSizes = false
    private var ultraSupport: UltraCaptureSupport? = null
    private var ultraInspection: UltraCaptureSupport.Inspection? = null
    private var ultraFailedThisSession = false
    private var ultraSelected = false
    private var activeUltraCameraX = false
    private var maxPixelShot: MaxPixelShot? = null
    private data class AccessoryLens(val selector: CameraSelector, val intrinsic: Float)
    private var rearAuxUltra: AccessoryLens? = null
    private var rearAuxDetail: AccessoryLens? = null
    private var activeAccessory: AccessoryLens? = null
    private var ultraShortcut = 0.6f

    private fun accessoryFor(mode: LensMode) = when (mode) {
        LensMode.ULTRA_WIDE -> rearAuxUltra
        LensMode.DETAIL_ZOOM -> rearAuxDetail
        else -> null
    }
    private var lensMode = LensMode.WIDE
    private var usingFrontCamera = false
    private var forceStandardCamera = false
    private var logicalUltraUsesStandard = false
    private var activeExtensionMode = ExtensionMode.NONE
    // Short-term quality fill-in (2026-12-24): what the bound pipeline
    // actually got, after capability + compat gating in bindCamera.
    @Volatile private var activeZsl = false
    @Volatile private var activeRawJpeg = false
    private var nightExtensionRequested = false
    private var pendingNightExtension: Boolean? = null
    private var lastNightExtensionSwitchMs = 0L
    private var pendingRearLens = LensMode.WIDE
    private var photoLook = PhotoLook.COLOR
    private val photoQuality = PhotoQuality.MAX
    private var captureProfile = OriginalCaptureProfile.AUTO
    private var standardResolutionOnly = false
    private var activeHighResolutionRequest = false
    private var cameraStreamReady = false
    private val shutterGate = ShutterGate()
    @Volatile private var shutterCaptureSeq = 0
    @Volatile private var captureStage = "idle"
    // Test hook (adb intent extra moon_simulate_hang): next shot gets no
    // takePicture callback, proving the compat degrade ladder retakes.
    @Volatile private var simulateHangOnce = false
    @Volatile private var activeCompatLevel = MoonCaptureCompat.LEVEL_FULL
    private val shutterWatchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "moon-shutter-watchdog").apply { isDaemon = true }
    }
    private var lastOriginalInfo: ImageUtils.OriginalInfo? = null
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var exposureMin = 0
    private var exposureMax = 0
    private var exposureIndex = 0
    private var exposureStep = 0f
    private var exposureAvailable = false
    private var exposureGestureStartIndex = 0
    private var lastHapticExposureIndex = Int.MIN_VALUE
    private var lastHapticZoomStep = Int.MIN_VALUE
    private var compositionGrid = CompositionGrid.OFF
    private val overlayEnabled get() = compositionGrid != CompositionGrid.OFF
    private var focusLocked = false
    private var focusEpoch = 0
    private var isAppResumed = false
    private val pendingGenerations = mutableListOf<PendingGeneration>()
    private val pendingJobs: Int
        get() = pendingGenerations.count { it.status != GenerationStatus.PAUSED }
    private val appPhotos = mutableListOf<GallerySaver.SavedPhoto>()
    private var currentPhotoIndex = -1
    private var viewingId: String? = null
    private var resultScale = 1f
    private var resultTranslationX = 0f
    private var resultTranslationY = 0f
    private var generationReceiverRegistered = false
    private var generationQueuePanel: AlertDialog? = null
    private var queueSavedWhileOpen = false
    private var refreshOpenGenerationQueue: (() -> Unit)? = null
    private var isFoldLayout = false
    private var viewerOpenedFromTimeline = false
    private var settingsOpen = false
    private var settingsUiBuilt = false
    // 设置面板懒构建：百余行 Row 不再在 onCreate 全量构建，首次打开设置才建。
    private val settingsUi: MoonSettingsPanel by lazy {
        val t0 = android.os.SystemClock.elapsedRealtime()
        MoonSettingsPanel(this, binding.settingsOverlay).also { panel ->
            panel.onUsagePageShown = { updateCostSummary() }
            panel.onCloudReregister = { confirmCloudReregister() }
            panel.onCloudAuthExpired = { confirmCloudReregister() }
            panel.onCameraStyleSelected = ::setCameraStyle
            panel.onReplayIntro = {
                onboardingLauncher.launch(Intent(this, OnboardingActivity::class.java)
                    .putExtra(OnboardingActivity.EXTRA_REPLAY, true))
            }
            wireSettingsUi(panel)
            panel.cameraStyle(retroChrome)
            panel.selectedRetroBody(retroBody)
            settingsUiBuilt = true
            android.util.Log.i("MoonPerf", "settings build ${android.os.SystemClock.elapsedRealtime() - t0}ms")
        }
    }
    private var importingSource = false
    private var importTicket = 0L
    private var displayedPhotoUri: Uri? = null
    private var pendingImportOriginalUri: Uri? = null
    private var activeFilmDraft: FilmDialogDraft? = null
    private var restoreViewerId: String? = null
    private var restoreViewerFromAlbum = false
    private var restoreFilmDraft: FilmDialogDraft? = null
    private var restoreTimelineAnchor: MoonTimelineAnchor? = null
    private var pendingSavedCopyFocus: Uri? = null
    private var deviceGalleryAnchor: MoonDeviceGalleryAnchor? = null
    private var deviceGalleryVideosOnLoad = false
    private var devicePhotoNavigation = emptyList<Uri>()
    private var importPhotoScale = 1f
    private var importPhotoGestureActive = false
    private var systemVideoDialog: AlertDialog? = null
    private var deviceGalleryAccessOnLoad: DevicePhotoAccess? = null
    private var refreshVideoDrawerSelection: (() -> Unit)? = null
    private var awaitingImportFilmRestore = false
    private var currentImportedOriginalUri: Uri? = null
    private var showingImportedOriginal = false
    private var viewerChromeHidden = false

    private data class PreviewRetry(val epoch: Long, val camera: Camera?, val preview: Preview?, val dueAt: Long)
    private var previewRecoveryEpoch = 0L
    private var pendingPreviewRetry: PreviewRetry? = null

    private val recoverPreview = object : Runnable {
        override fun run() {
            val retry = pendingPreviewRetry ?: return
            if (camera !== retry.camera || previewUseCase !== retry.preview) {
                pendingPreviewRetry = null
                return
            }
            val verdict = PreviewRecoveryPolicy.decide(previewRecoveryEpoch, retry.epoch,
                isAppResumed && !isDestroyed && !isFinishing && !videoMode && isCameraViewVisible(),
                shutterGate.busy || recording != null || recordingStopping || maxPixelShot != null || cuePending,
                cameraStreamReady, retry.camera?.cameraInfo?.cameraState?.value?.error != null,
                previewRecoveryAttempts, MAX_PREVIEW_RECOVERY_ATTEMPTS)
            if (verdict == PreviewRecoveryPolicy.Decision.DEFER_UNTIL_IDLE) {
                binding.root.postDelayed(this, 250L)
                return
            }
            pendingPreviewRetry = null
            if (verdict != PreviewRecoveryPolicy.Decision.REBIND) return
            previewRecoveryAttempts += 1
            if (activeUltraCameraX) {
                disable200("200 MP 取景未就绪，已恢复常规拍摄")
            } else if (activeHighResolutionRequest) {
                disableHighResolutionForSession()
            } else if (activeDeviceSizes) {
                suspendDeviceSizes = true
            }
            if (previewRecoveryAttempts == MAX_PREVIEW_RECOVERY_ATTEMPTS) {
                suppressExtensionsForRecovery = true
                // Preview never streaming is the same OEM pipeline failure
                // as a capture hang (black viewfinder + zoom failures on
                // Flyme): degrade the compat level persistently so the
                // rebind uses the simpler stream combination, and the
                // next launch starts there directly.
                val newLevel = MoonCaptureCompat.recordHang(
                    this@MainActivity, captureProfile, usingFrontCamera)
                MoonCaptureTrace.log(this@MainActivity, "preview-compat-degrade",
                    "newLevel=" + newLevel)
                Log.w(CAMERA_LOG_TAG, "Preview recovery falling back to standard CameraX pipeline")
            } else {
                Log.w(CAMERA_LOG_TAG, "Preview did not resume; rebuilding camera session")
            }
            bindCamera()
        }
    }

    private fun cancelPreviewRecovery() {
        pendingPreviewRetry = null
        binding.root.removeCallbacks(recoverPreview)
    }

    private sealed interface ViewerItem {
        val stableId: String

        data class Pending(val generation: PendingGeneration) : ViewerItem {
            override val stableId: String = "pending:${generation.id}"
        }

        data class Saved(val photo: GallerySaver.SavedPhoto) : ViewerItem {
            override val stableId: String = "saved:${photo.uri}"
        }
    }

    private val generationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != GenerationEvents.ACTION_STATE_CHANGED) return
            val status = intent.getStringExtra(GenerationEvents.EXTRA_STATUS)
            val jobId = intent.getStringExtra(GenerationEvents.EXTRA_JOB_ID)
            val completedUri = intent.getStringExtra(GenerationEvents.EXTRA_RESULT_URI)
                ?.let(Uri::parse)
            val error = intent.getStringExtra(GenerationEvents.EXTRA_ERROR)
            val follow = MoonGenerationFocus.followsCompletion(
                visible = binding.resultOverlay.visibility == View.VISIBLE,
                completed = status == GenerationEvents.STATUS_COMPLETED,
                jobId = jobId,
                resultInput = intent.getStringExtra(GenerationEvents.EXTRA_INPUT_URI),
                shownJobId = (currentViewerItem() as? ViewerItem.Pending)?.generation?.id,
                shownPhoto = displayedPhotoUri?.toString()
            )
            refreshGenerationState(
                completedUri.takeIf { follow },
                reloadPhotos = status == GenerationEvents.STATUS_COMPLETED
            )
            if (generationQueuePanel?.isShowing == true && status == GenerationEvents.STATUS_COMPLETED && completedUri != null) {
                queueSavedWhileOpen = true
            }
            refreshOpenGenerationQueue?.invoke()
            if (status == GenerationEvents.STATUS_COMPLETED || status == GenerationEvents.STATUS_SAVING) {
                if (settingsOpen && settingsUi.page == MoonSettingsPanel.Page.SERVICE) refreshProviderStatus()
            }
            if (status == GenerationEvents.STATUS_COMPLETED) {
                playHaptic(HapticCue.CONFIRM)
                if (!error.isNullOrBlank()) showMoonNotice(error, Toast.LENGTH_LONG)
            }
            if (status == GenerationEvents.STATUS_FAILED && !error.isNullOrBlank()) {
                playHaptic(HapticCue.REJECT)
                showMoonNotice(MoonI18n.tr(this@MainActivity, "冲洗已暂停：$error"), Toast.LENGTH_LONG)
            }
        }
    }

    private val applyPendingNightExtension = Runnable {
        val requested = pendingNightExtension ?: return@Runnable
        pendingNightExtension = null
        if (!isAppResumed || captureProfile != OriginalCaptureProfile.AUTO ||
            !binding.shutterButton.isEnabled || requested == nightExtensionRequested) return@Runnable
        nightExtensionRequested = requested
        lastNightExtensionSwitchMs = SystemClock.elapsedRealtime()
        Log.i(CAMERA_LOG_TAG, "Ambient light selected ${if (requested) "NIGHT" else "STANDARD"}")
        // Keep the live session stable; pick the newly detected light mode on the next intentional bind.
        if (!forceStandardCamera && camera == null && isCameraViewVisible()) bindCamera()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        framePrefs.edit().putBoolean("camera_permission_returned", true).apply()
        if (granted) {
            startCamera()
            requestNotificationPermissionIfNeeded()
        } else {
            showCameraPermissionError()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val deviceGalleryPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (binding.rollTimelineOverlay.visibility != View.VISIBLE) return@registerForActivityResult
        showDeviceGallery()
    }

    private val deviceVideoPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (timelineMedia == "device" && binding.rollTimelineOverlay.visibility == View.VISIBLE) {
            showDeviceGallery()
        }
    }

    // 删除非本 App 创建的照片需系统授权（createDeleteRequest /
    // RecoverableSecurityException），授权回来后重试删除并刷新。
    private var pendingDeletePhoto: GallerySaver.SavedPhoto? = null
    private val deleteConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val photo = pendingDeletePhoto
        pendingDeletePhoto = null
        if (photo == null) return@registerForActivityResult
        if (result.resultCode == RESULT_OK) deletePhoto(photo, afterConsent = true)
        else showError(MoonI18n.tr(this, "未删除"), "你取消了系统授权，照片还在相册里。")
    }
    // 批量删除授权：非本 App 的媒体一次 createDeleteRequest 全部授权。
    private data class PendingBatchDelete(
        val consentUris: List<Uri>, val deleted: Set<Uri>, val failed: Int,
        val noun: String, val onDone: (Set<Uri>, Int) -> Pair<Int, Int>
    )
    private var pendingBatchDelete: PendingBatchDelete? = null
    private val batchDeleteConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingBatchDelete
        pendingBatchDelete = null
        if (pending == null) return@registerForActivityResult
        if (result.resultCode != RESULT_OK) {
            finishBatchDelete(pending.deleted, pending.failed + pending.consentUris.size,
                pending.noun, pending.onDone, cancelled = true)
            return@registerForActivityResult
        }
        // 授权通过后系统已代删，逐张复核去向，不假装成功。
        galleryExecutor.execute {
            val gone = pending.consentUris.filter { !GallerySaver.stillExists(this, it) }
            runOnUiThread {
                finishBatchDelete(pending.deleted + gone,
                    pending.failed + (pending.consentUris.size - gone.size),
                    pending.noun, pending.onDone, cancelled = false)
            }
        }
    }
    private var overwriteConsentCallback: ((Boolean) -> Unit)? = null
    private val overwriteConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val callback = overwriteConsentCallback
        overwriteConsentCallback = null
        callback?.invoke(result.resultCode == RESULT_OK)
    }

    /**
     * 修图覆盖原图授权：自有条目直接可写；他人的 JPEG 先弹系统授权，
     * 拒绝/不支持的条目不在返回集合里，调用方对它们另存并提示。
     * 开关关闭时返回空集，走原有另存路径。
     */
    private fun withOverwriteConsent(uris: List<Uri>, proceed: (Set<Uri>) -> Unit) {
        if (!MoonSaveOptions.overwriteOnEdit(this)) { proceed(emptySet()); return }
        if (overwriteConsentCallback != null) {
            // 已有授权请求在途：不能覆盖回调让前一个流程静默死掉，本次直接另存。
            showMoonNotice(MoonI18n.tr(this, "已有覆盖授权请求进行中，本次将另存成片"), Toast.LENGTH_LONG)
            proceed(emptySet()); return
        }
        val overwritable = uris.filter { MoonSaveOptions.isOverwritableType(this, it) }
        val owned = overwritable.filter { MoonSaveOptions.canOverwriteWithoutConsent(this, it) }.toSet()
        val needConsent = overwritable.filter { MoonSaveOptions.needsWriteConsent(this, it) }
        val unsupported = uris.size - overwritable.size
        if (unsupported > 0) showMoonNotice(MoonI18n.tr(this, "非 JPEG 照片不能覆盖原图，将另存成片"), Toast.LENGTH_LONG)
        if (needConsent.isEmpty()) {
            if (owned.isEmpty() && uris.isNotEmpty() && unsupported == 0)
                showMoonNotice(MoonI18n.tr(this, "这张照片无法覆盖原图，将另存成片"), Toast.LENGTH_LONG)
            proceed(owned); return
        }
        overwriteConsentCallback = { granted ->
            if (!granted) showMoonNotice(MoonI18n.tr(this, "未获授权，将另存成片，原图不动"), Toast.LENGTH_LONG)
            proceed(if (granted) owned + needConsent else owned)
        }
        // needConsent is only non-empty on API 30+ (MoonSaveOptions.needsWriteConsent);
        // the explicit check keeps lint's NewApi analysis honest on minSdk 29.
        if (Build.VERSION.SDK_INT < 30) {
            overwriteConsentCallback = null
            proceed(owned); return
        }
        runCatching {
            val pending = android.provider.MediaStore.createWriteRequest(contentResolver, needConsent)
            overwriteConsentLauncher.launch(
                androidx.activity.result.IntentSenderRequest.Builder(pending.intentSender).build())
        }.onFailure {
            overwriteConsentCallback = null
            showMoonNotice(MoonI18n.tr(this, "无法请求覆盖授权，将另存成片"), Toast.LENGTH_LONG)
            proceed(owned)
        }
    }

    private var externalArchiveInput: Uri? = null
    private var externalArchiveReturn: Pair<Uri, Uri>? = null
    private val externalArchiveLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expected = externalArchiveInput
        externalArchiveInput = null
        val saved = result.data?.data?.takeIf { it.scheme == "content" }
        if (result.resultCode != RESULT_OK || expected == null || saved == null) return@registerForActivityResult
        externalArchiveReturn = expected to saved
        if (isAppResumed) refreshAfterArchive()
    }

    private fun refreshAfterArchive() {
        val returned = externalArchiveReturn
        externalArchiveReturn = null
        val preferred = returned?.second?.takeIf {
            binding.resultOverlay.visibility == View.VISIBLE && displayedPhotoUri == returned.first
        }
        loadPhotoLibrary(preferredUri = preferred)
    }

    private val onboardingLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        handleIntroAction(result.data?.getStringExtra(OnboardingActivity.EXTRA_ACTION))
    }

    /** Intro exits that land somewhere other than the camera. */
    private fun handleIntroAction(action: String?) {
        when (action) {
            "account" -> showSettings(firstRun = false)
            "library" -> binding.root.post { showQuickPresets() }
        }
    }

    private val importPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        showImportEditor(uri)
    }

    private sealed interface PromptDocument {
        data class Text(val prompt: String) : PromptDocument
        data class Pack(val recipes: List<GradeRecipe>) : PromptDocument
    }

    private var openingPromptDocument = false
    private val reversePhotoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (::gradeDialogs.isInitialized) gradeDialogs.acceptReverseReference(uri)
    }

    private val directorReferences by lazy { MoonDirectorReferenceStore(this) }
    private var localDirectorReferences = emptyList<MoonDirectorReferenceStore.Reference>()
    private var directorReferenceBitmap: android.graphics.Bitmap? = null
    private val directorReferenceRequest = MoonDirectorReferenceRequest()
    private val directorReferencePicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        galleryExecutor.execute {
            val result = runCatching { directorReferences.importImage(uri) }.getOrNull()
            val local = runCatching { directorReferences.list() }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                localDirectorReferences = local
                if (result == null) {
                    showMoonNotice(getString(R.string.moon_local_ref_save_failed), Toast.LENGTH_SHORT)
                } else {
                    // Importing an asset must not change a selection made while decoding it.
                    // The normal template selection path owns activation and the recent-use record.
                    showMoonNotice(getString(R.string.moon_local_ref_saved), Toast.LENGTH_SHORT)
                }
                if (drawerOpen && directorInPhoto()) renderCameraDrawer()
                syncDirectorOverlay()
            }
        }
    }

    private val directorPackStore by lazy { MoonDirectorStaticPackStore(File(noBackupFilesDir, "moon_director_packs")) }
    private var installedPackGuides = emptyList<MoonDirectorTemplate>()
    private var inspectingDirectorPack = false
    private val directorPackPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            inspectingDirectorPack = false
            return@registerForActivityResult
        }
        galleryExecutor.execute {
            val result = runCatching {
                require(uri.scheme == "content")
                contentResolver.openInputStream(uri)?.use { MoonDirectorStaticPackStore.inspect(it) }
                    ?: error("Could not read template pack")
            }
            runOnUiThread {
                inspectingDirectorPack = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.fold(onSuccess = { preview ->
                    val pack = preview.pack
                    val templates = pack.templates.joinToString("\n") { "• ${it.title}  ·  ${it.category}" }
                    val summary = getString(R.string.moon_pack_preview_summary, pack.packId, pack.version, pack.templates.size, pack.assets.size)
                    val dialog = AlertDialog.Builder(this).setTitle(R.string.moon_pack_preview_title)
                        .setMessage("$summary\n\n$templates")
                    if (pack.templates.isNotEmpty()) {
                        dialog.setNegativeButton(android.R.string.cancel, null)
                        dialog.setPositiveButton(R.string.moon_pack_install) { _, _ ->
                            galleryExecutor.execute {
                                val installed = runCatching { directorPackStore.install(preview, MoonDirectorPackImages::probe) }.getOrNull()
                                val guides = if (installed == MoonDirectorStaticPackStore.Result.INSTALLED)
                                    runCatching { directorPackStore.guides() }.getOrNull() else null
                                runOnUiThread installedResult@{
                                    if (isFinishing || isDestroyed) return@installedResult
                                    if (guides != null) {
                                        installedPackGuides = guides
                                        if (drawerOpen && directorInPhoto()) renderCameraDrawer()
                                    }
                                    val notice = when (installed) {
                                        MoonDirectorStaticPackStore.Result.INSTALLED -> R.string.moon_pack_installed
                                        MoonDirectorStaticPackStore.Result.EXISTS -> R.string.moon_pack_exists
                                        MoonDirectorStaticPackStore.Result.FULL -> R.string.moon_pack_full
                                        MoonDirectorStaticPackStore.Result.PHOTOS_UNSUPPORTED -> R.string.moon_pack_photo_failed
                                        else -> R.string.moon_pack_install_failed
                                    }
                                    showMoonNotice(getString(notice), Toast.LENGTH_LONG)
                                }
                            }
                        }
                    } else dialog.setPositiveButton(android.R.string.ok, null)
                    dialog.showMoonConfirmation(this)
                }, onFailure = {
                    showMoonNotice(getString(R.string.moon_pack_preview_failed), Toast.LENGTH_LONG)
                })
            }
        }
    }

    private val photoFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val configured = runCatching { MoonPhotoDestination.selectCustom(this, uri) }.isSuccess
            showMoonNotice(if (configured) "已更新照片保存位置" else "请选择内部存储中 DCIM 或 Pictures 的子文件夹", Toast.LENGTH_LONG)
            if (settingsUiBuilt) settingsUi.refreshPhotoDestination()
        }
    }

    private val importPresetPackLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            openingPromptDocument = false
            return@registerForActivityResult
        }
        galleryExecutor.execute {
            val parsed = runCatching<PromptDocument> {
                require(uri.scheme == "content") { "请选择系统文件应用中的文件。" }
                val extension = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                    ?.substringAfterLast('.', "")?.lowercase(java.util.Locale.ROOT)
                val isPack = extension == "json" || contentResolver.getType(uri) == "application/json"
                contentResolver.openInputStream(uri)?.use { input ->
                    if (isPack) PromptDocument.Pack(PresetPack.read(input))
                    else PromptDocument.Text(MoonPromptIntake.readText(input))
                } ?: error("无法打开文件")
            }
            runOnUiThread {
                openingPromptDocument = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                parsed.onSuccess { result ->
                    if (gradeDialogs.editorOpen) {
                        showMoonNotice(MoonI18n.tr(this, "已有未关闭的提示词编辑页，未覆盖草稿"), Toast.LENGTH_SHORT)
                        return@onSuccess
                    }
                    when (result) {
                        is PromptDocument.Text -> openQuickPromptEditor(result.prompt)
                        is PromptDocument.Pack -> if (result.recipes.size == 1) {
                            val one = result.recipes.single()
                            openQuickPromptEditor(restored = MoonPromptIntake.Draft(one.title, one.direction, one.category.ordinal, true))
                        } else confirmPresetPackImport(result.recipes)
                    }
                }.onFailure {
                    val reason = if (it is IllegalArgumentException || it is IllegalStateException)
                        it.message?.take(140) else null
                    showError(MoonI18n.tr(this, "未导入提示词"), reason ?: "请选择 UTF-8 文本或有效的 Moon JSON 方案包。")
                }
            }
        }
    }

    private fun openPromptDocument() {
        if (openingPromptDocument) return
        openingPromptDocument = true
        runCatching { importPresetPackLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            .onFailure {
                openingPromptDocument = false
                showError(MoonI18n.tr(this, "无法打开文件选择器"), "请确认系统文件应用可用。")
            }
    }

    private fun openQuickPromptEditor(text: String? = null, restored: MoonPromptIntake.Draft? = null) {
        gradeDialogs.quickInput(gradePresets.selectedOrNull()?.id ?: "", text, restored) { refreshGradeLabels() }
    }

    private fun handleMoonLaunch(incoming: MoonPromptIntake.Incoming) {
        if (gradeDialogs.editorOpen || openingPromptDocument) {
            showMoonNotice(MoonI18n.tr(this, "已有提示词操作，请先完成或返回"), Toast.LENGTH_SHORT)
            return
        }
        when (incoming.route) {
            // Existing pinned shortcuts keep working, but both now open text intake.
            MoonPromptIntake.Route.WRITE, MoonPromptIntake.Route.IMPORT -> openQuickPromptEditor()
            MoonPromptIntake.Route.SHARED -> runCatching { MoonPromptIntake.checkedText(incoming.text) }
                .onSuccess { openQuickPromptEditor(it) }
                .onFailure { showError(MoonI18n.tr(this, "未读取到可导入的提示词"), "请分享 1–12000 字的纯文本，或在 Moon 中选择文件。") }
            MoonPromptIntake.Route.PHOTO, MoonPromptIntake.Route.AI -> {
                // Never interrupt a capture or discard an in-progress settings/gallery operation.
                if (!isCameraViewVisible() || recording != null || cuePending || shutterGate.busy) {
                    showMoonNotice(MoonI18n.tr(this, "请先完成当前操作再切换相机模式"), Toast.LENGTH_SHORT)
                    return
                }
                setCameraMode(if (incoming.route == MoonPromptIntake.Route.AI) 1 else 0)
                requestCameraIfNeeded()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        MoonPromptIntake.forwarded(intent)?.let { incoming -> binding.root.post { handleMoonLaunch(incoming) } }
    }

    private val exportPresetPackLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val content = gradePresets.exportPack()
        galleryExecutor.execute {
            val saved = runCatching {
                val output = contentResolver.openOutputStream(uri, "wt") ?: error("无法写入文件")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
            }.isSuccess
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    showMoonNotice(if (saved) "已导出自定义方案包" else "未能导出方案包", Toast.LENGTH_LONG)
                }
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val day = MoonAppearance.isDay(newBase)
        delegate.localNightMode = when {
            MoonAppearance.choice(newBase) == MoonAppearance.Choice.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            day -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
        super.attachBaseContext(MoonAppearance.withPalette(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        simulateHangOnce = intent?.getBooleanExtra("moon_simulate_hang", false) == true
        intent?.getIntExtra("moon_compat_level", -1)?.takeIf { it >= 0 }?.let {
            MoonCaptureCompat.forceLevel(this, it)
        }
        // 崩溃记录：闪退前把异常类型+栈顶帧写进本机错误日志（不含提示词/照片），
        // 下次启动随匿名上报发出，关于页也能导出。记录后交回系统默认处理。
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val frames = error.stackTrace.take(6)
                    .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                MoonErrorLog.record(applicationContext, "crash",
                    "${error.javaClass.simpleName}: ${error.message} @ $frames")
            } catch (ignored: Throwable) {}
            previousHandler?.uncaughtException(thread, error)
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 提示词包磁盘解析移后台与 inflate 并行，首帧不等 JSON。
        Thread {
            runCatching { MoonPromptPack.ensureLoaded(applicationContext) }
            runCatching { MoonAuthorPacks.ensureLoaded(applicationContext) }
        }.start()
        // App 内更新等启动网络任务延后到取景器起来之后（见下方 postDelayed），
        // 不与相机绑定抢主线程/网络栈初始化。
        baseViewConstraints = ConstraintSet().apply { clone(binding.root) }

        keyStore = SecureApiKeyStore(this)
        syncActiveImageProfile()
        // Preserve the existing behavior on upgrade; fresh installs start in manual mode.
        val capturePrefs = getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE)
        if (!capturePrefs.contains(KEY_AUTO_DEVELOP)) {
            capturePrefs.edit().putBoolean(KEY_AUTO_DEVELOP, editingProvider() != null).apply()
        }
        MoonDiptych.load(this)
        MoonRecipeSubjects.load(this)
        gradePresets = GradePresetStore(this)
        // 性能（2026-12-24）：启动网络任务（更新检查/配方同步/提示词包/
        // 导演线/遥测/诊断）全部延后 1.2 秒，冷启动先把取景器立起来；
        // 均为静默后台任务，延后不改变语义，失败照旧静默下次补。
        binding.root.postDelayed({
            if (isDestroyed || isFinishing) return@postDelayed
            if (!BuildConfig.PLAY_BUILD) MoonAppUpdate.autoCheck(this)
            MoonPromptSync.syncNow(this)
            MoonPromptPack.fetch(this) { result ->
                if (result is MoonPromptPack.FetchResult.Updated) {
                    showMoonNotice(MoonI18n.tr(this, "提示词库已更新"), Toast.LENGTH_SHORT)
                }
            }
            MoonDirectorGuidePack.fetch(this) { result ->
                if (result is MoonDirectorGuidePack.FetchResult.Updated) {
                    if (!isDestroyed) syncDirectorOverlay()
                    showMoonNotice(MoonI18n.tr(this, "构图导演线已更新"), Toast.LENGTH_SHORT)
                }
            }
            MoonTelemetry.flush(this)
            MoonDiagUpload.upload(this, "launch")
        }, 1200)
        gradeDialogs = GradePresetDialogs(this, gradePresets).also {
            it.pickReverseReference = {
                reversePhotoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            it.packActions = ::showPresetPackActions
            it.bindActualPreview = ::bindRecipePreview
            it.isAutoActive = { autoDevelop() && editingProvider() != null }
        }
        budgetStore = MonthlyBudgetStore(this)
        generationStore = GenerationStore(this)
        importLinkStore = ImportLinkStore(this)
        recipeCovers = RecipeCoverStore(this)
        cameraExecutor = Executors.newSingleThreadExecutor()
        galleryExecutor = Executors.newSingleThreadExecutor()
        importExecutor = Executors.newSingleThreadExecutor()
        previews = PhotoPreviewLoader(this)
        pendingGenerations += generationStore.list()
        // 进程被杀/重启后，未完成的冲洗任务自动恢复（云任务同任务号幂等，不重复扣点）。
        if (pendingGenerations.any { it.status != GenerationStatus.PAUSED }) {
            runCatching { GenerationWorkScheduler.enqueue(this) }
        }
        // 启动清理可能扫很多文件，不能堵住第一张照片的保存队列。
        galleryExecutor.execute { cleanupOrphanPendingFiles() }
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
        configureOrientationListener()

        configureWindow()
        restoreCameraPreferences()
        val initialMode = MoonLaunchMode.restore(
            savedInstanceState?.takeIf { it.containsKey(MoonLaunchMode.INSTANCE_MODE) }
                ?.getInt(MoonLaunchMode.INSTANCE_MODE),
            framePrefs.getString(MoonLaunchMode.PREF, null),
            framePrefs.getInt(MoonLaunchMode.LAST_MODE, 0)
        )
        // Restoring UI mode must never start a capture or submit an AI job.
        videoMode = initialMode == -1
        directCapture = initialMode == 1
        toolsMode = initialMode == 2
        configureGestures()
        configureResultGestures()
        // 复古机身入口已隐藏（Otto 2026-12-23）：固定默认外观，
        // 已选过复古的用户升级后回到默认，偏好值留着不读。
        retroChrome = false
        configureControls()
        retroBody = RetroCameraBody.FILM_35
        stillFrame = StillFrame.entries.firstOrNull { it.name == framePrefs.getString("moon_still_frame", null) } ?: StillFrame.FULL
        renderCameraChrome()
        configureBackNavigation()
        binding.retroFaceHost.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if(l!=ol || t!=ot || r!=or || b!=ob) updateRetroControls()
        }
        binding.viewfinderContainer.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                updateStillFraming()
                updateRetroControls()
                if (camera != null && framedStill()) scheduleStillViewportUpdate()
            }
        }
        applyAdaptiveFoldLayout()
        openingPromptDocument = savedInstanceState?.getBoolean("moon_prompt_document_open") == true
        val promptDraft = MoonPromptIntake.draft(savedInstanceState?.getBundle("moon_prompt_draft"))
        val incoming = if (savedInstanceState == null) MoonPromptIntake.forwarded(intent) else null
        if (promptDraft == null && incoming == null && !openingPromptDocument) requestCameraIfNeeded()
        if (savedInstanceState?.getBoolean(SHOW_SETTINGS) == true) {
            showSettings(firstRun = false)
            val restorePage = MoonSettingsPanel.Page.entries.firstOrNull { it.name == savedInstanceState.getString("moon_settings_page") }
            if (restorePage in setOf(MoonSettingsPanel.Page.HELP, MoonSettingsPanel.Page.HELP_ANSWER)) {
                settingsUi.restoreHelpNavigation(
                    savedInstanceState.getString("moon_help_query"),
                    savedInstanceState.getString("moon_help_topic"),
                    savedInstanceState.getInt("moon_help_list_scroll"),
                    savedInstanceState.getBoolean("moon_help_from_api_intro")
                )
            }
            restorePage?.let(settingsUi::show)
            settingsUi.restoreScroll(savedInstanceState.getInt("moon_settings_scroll"))
        } else {
            savedInstanceState?.getBundle("moon_gallery_state")?.let(::restoreGallery)
        }
        if (pendingGenerations.isNotEmpty()) GenerationWorkScheduler.enqueue(this)

        android.util.Log.i("MoonPerf", "onCreate done")
        // 无密钥模式也允许正常拍摄。
        binding.root.post {
            if (promptDraft != null) openQuickPromptEditor(restored = promptDraft)
            else incoming?.let(::handleMoonLaunch)
            if (savedInstanceState == null) {
                handleIntroAction(intent.getStringExtra(OnboardingActivity.EXTRA_ACTION))
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(MoonLaunchMode.INSTANCE_MODE, cameraMode())
        gradeDialogs.snapshotDraft()?.let { outState.putBundle("moon_prompt_draft", it.toBundle()) }
        outState.putBoolean("moon_prompt_document_open", openingPromptDocument)
        outState.putBoolean(SHOW_SETTINGS, settingsOpen)
        if (settingsOpen) {
            outState.putString("moon_settings_page", settingsUi.page.name)
            outState.putInt("moon_settings_scroll", settingsUi.scrollPosition())
            if (settingsUi.page in setOf(MoonSettingsPanel.Page.HELP, MoonSettingsPanel.Page.HELP_ANSWER)) {
                val help = settingsUi.currentHelpNavigation()
                outState.putString("moon_help_query", help.query)
                outState.putString("moon_help_topic", help.topicTitle)
                outState.putInt("moon_help_list_scroll", help.listOffset)
                outState.putBoolean("moon_help_from_api_intro", help.viaApiIntro)
            }
        }
        if (!settingsOpen) captureGalleryState()?.let { outState.putBundle("moon_gallery_state", it) }
        super.onSaveInstanceState(outState)
    }

    private fun captureGalleryState(): Bundle? {
        val editor = binding.importEditorOverlay.visibility == View.VISIBLE
        val viewer = binding.resultOverlay.visibility == View.VISIBLE
        val timeline = binding.rollTimelineOverlay.visibility == View.VISIBLE
        if (!editor && !viewer && !timeline) return null
        return Bundle().apply {
            putBoolean("timeline", timeline || (viewer && viewerOpenedFromTimeline))
            putString("media", if (timelineMedia == "player") "video" else timelineMedia)
            putString("filter", rollFilter.kind.name)
            putInt("timelineLimit", timelineLimit)
            if (timelineMedia == "device") deviceGalleryAnchor?.let { anchor ->
                putString("deviceAnchorUri", anchor.photo.toString())
                putLong("deviceAnchorId", anchor.mediaId)
                anchor.dateAdded?.let { putLong("deviceAnchorDate", it) }
                putInt("deviceAnchorTop", anchor.topPx)
            }
            if (timeline && pendingSavedCopyFocus != null) putString("savedCopyFocus", pendingSavedCopyFocus.toString())
            putString("category", rollFilter.category?.name)
            putString("title", rollFilter.title)
            (restoreTimelineAnchor ?: if (viewer) returnAlbumAnchor else timelineRecycler.saveAnchor())?.let {
                putString("moonTimelineMonth", it.month)
                putString("moonTimelinePhoto", it.photoGroup)
                putInt("moonTimelineTop", it.offset)
            }
            putString("viewer", if (viewer) viewingId else restoreViewerId)
            if (editor) putString("input", pendingImportOriginalUri?.toString())
            (activeFilmDraft ?: restoreFilmDraft)?.let {
                putString("filmRecipe", it.recipeName)
                putInt("filmStrength", it.strength)
                putBoolean("filmCompare", it.comparing)
                putBoolean("filmSaving", it.saving)
            }
            if (editor && importingSource) putBoolean("importSaving", true)
        }
    }

    private fun restoreGallery(state: Bundle) {
        val timeline = state.getBoolean("timeline")
        timelineLimit = state.getInt("timelineLimit", TILE_PAGE_SIZE).coerceIn(TILE_PAGE_SIZE, 2400)
        pendingSavedCopyFocus = state.getString("savedCopyFocus")?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        deviceGalleryAnchor = state.getString("deviceAnchorUri")?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" && it.authority == "media" }?.let { photo ->
                MoonDeviceGalleryAnchor(photo, state.getLong("deviceAnchorDate").takeIf { state.containsKey("deviceAnchorDate") },
                    state.getLong("deviceAnchorId"), state.getInt("deviceAnchorTop"))
            }
        rollFilter = RollFilter(
            RollFilter.Kind.entries.firstOrNull { it.name == state.getString("filter") } ?: RollFilter.Kind.ALL,
            PresetCategory.entries.firstOrNull { it.name == state.getString("category") },
            state.getString("title")
        ).let { previous ->
            if (previous.kind == RollFilter.Kind.CATEGORY) RollFilter(RollFilter.Kind.DEVELOPED) else previous
        }
        val pendingFilm = state.getString("filmRecipe")?.let {
            FilmDialogDraft(it, state.getInt("filmStrength", 100).coerceIn(0, 100), state.getBoolean("filmCompare"))
        }
        val interruptedWrite = state.getBoolean("filmSaving") || state.getBoolean("importSaving")
        val input = state.getString("input")?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        restoreViewerId = state.getString("viewer")
        restoreViewerFromAlbum = timeline
        restoreTimelineAnchor = state.getString("moonTimelineMonth")?.let {
            MoonTimelineAnchor(it, state.getString("moonTimelinePhoto"), state.getInt("moonTimelineTop"))
        }
        returnAlbumAnchor = restoreTimelineAnchor
        if (timeline || restoreViewerId != null || input != null) {
            binding.frontCameraButton.visibility = View.GONE
            binding.rollTimelineOverlay.visibility = View.VISIBLE
            binding.rollTimelineOverlay.bringToFront()
            when (state.getString("media")) {
                "device" -> showDeviceGallery()
                "video" -> showVideoRoll()
                else -> renderRollTimeline()
            }
        }
        if (input != null) showImportEditor(input)
        if (interruptedWrite) {
            showMoonNotice(MoonI18n.tr(this, "保存状态未能恢复，请先到 Moon 相册确认，不会重复保存。"), Toast.LENGTH_LONG)
        } else if (pendingFilm != null) {
            restoreFilmDraft = pendingFilm
            if (input != null) {
                val ticket = importTicket
                awaitingImportFilmRestore = true
                binding.root.post {
                    if (!isDestroyed && !isFinishing && importTicket == ticket &&
                        binding.importEditorOverlay.visibility == View.VISIBLE) {
                        awaitingImportFilmRestore = false
                        restoreFilmDraft = null
                        editDevicePhotoLocally(pendingFilm)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isAppResumed = true
        previewRecoveryAttempts = 0
        suppressExtensionsForRecovery = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Sensor events are paused while backgrounded; never carry old bearing into a new session.
        sensorTargetRotation = null
        syncDisplayRotation()
        if (orientationEventListener.canDetectOrientation()) orientationEventListener.enable()
        updateRotationSensorRegistration()
        updateBudgetIndicator()
        refreshPendingGenerations()
        refreshOpenGenerationQueue?.invoke()
        if (settingsOpen && settingsUi.page == MoonSettingsPanel.Page.SERVICE) refreshProviderStatus()
        refreshAfterArchive()
        // Android can update Selected Photos Access in Settings without killing the process.
        if (timelineMedia == "device" && binding.rollTimelineOverlay.visibility == View.VISIBLE &&
            binding.importEditorOverlay.visibility != View.VISIBLE &&
            (deviceGalleryAccessOnLoad != devicePhotoAccess() || devicePhotoAccess() == DevicePhotoAccess.SELECTED ||
                deviceGalleryVideosOnLoad != canBrowseDeviceVideos())
        ) showDeviceGallery()
        timelineRecycler.activateImages(binding.rollTimelineOverlay.visibility == View.VISIBLE && timelineMedia == null)
        previews.invalidateRecipeCovers()
        updateProcessingIndicators()
        resumeCameraSession()
    }

    override fun onStart() {
        super.onStart()
        displayManager?.registerDisplayListener(displayListener, null)
        if (!generationReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                generationReceiver,
                IntentFilter(GenerationEvents.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            generationReceiverRegistered = true
        }
    }

    override fun onStop() {
        systemVideoDialog?.dismiss()
        displayManager?.unregisterDisplayListener(displayListener)
        if (generationReceiverRegistered) {
            unregisterReceiver(generationReceiver)
            generationReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onPause() {
        restoreFillBrightness()
        stopDirectorOneShot()
        directorSpeech?.stop()
        cancelCameraCountdown()
        isAppResumed = false
        cuePending = false
        cueTicket++
        shutterGate.clearExit()
        if (Build.VERSION.SDK_INT >= 31) maxPixelShot?.cancel()
        stopCameraSession()
        orientationEventListener.disable()
        binding.root.removeCallbacks(applyPendingNightExtension)
        pendingNightExtension = null
        sensorManager.unregisterListener(this)
        binding.thumbnailLoadingBorder.stop()
        binding.resultProcessingAnimation.stop()
        binding.generationEffect.stop()
        binding.foldProcessingAnimation.stop()
        binding.foldGenerationEffect.stop()
        timelineRecycler.activateImages(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        binding.root.post {
            hideSystemBars()
            applyAdaptiveFoldLayout()
            syncDisplayRotation()
            ViewCompat.requestApplyInsets(binding.root)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val volumeKey = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!volumeKey || !isCameraViewVisible()) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0 && binding.shutterButton.isEnabled) {
            binding.shutterButton.performClick()
        }
        return true
    }

    private var cameraSafe = androidx.core.graphics.Insets.NONE
    private var swipeCanOpenDrawer = false
    private var swipeDrawer = false
    private var captureRecipeSheet: AlertDialog? = null
    private val baseOverlayPadding = mutableMapOf<Int, Rect>()
    private fun configureWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Backgrounds extend to the physical screen edges; camera and settings controls
        // still honor the actual display-cutout insets below.
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or
                WindowInsetsCompat.Type.mandatorySystemGestures() or WindowInsetsCompat.Type.displayCutout())
            // 设置页背景要铺满顶边（沉浸式），insets 由 MoonSettingsPanel 自己
            // 加在内容上；这里只给其余浮层加 padding。
            for (surface in listOf(binding.rollTimelineOverlay,binding.resultOverlay,binding.importEditorOverlay)) {
                val original = baseOverlayPadding.getOrPut(surface.id) {
                    Rect(surface.paddingLeft,surface.paddingTop,surface.paddingRight,surface.paddingBottom)
                }
                surface.setPadding(original.left+edges.left,original.top+edges.top,
                    original.right+edges.right,original.bottom+edges.bottom)
            }
            if (cameraSafe != edges) {
                cameraSafe = edges
                if (::baseViewConstraints.isInitialized) applyAdaptiveFoldLayout()
            }
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
        binding.root.viewTreeObserver.addOnGlobalLayoutListener { updateSystemBarAppearance() }
        hideSystemBars()
    }

    private fun configureOrientationListener() {
        orientationEventListener = object : OrientationEventListener(this, SensorManager.SENSOR_DELAY_UI) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                sensorTargetRotation = CameraOrientation.surfaceQuarter(orientation, sensorTargetRotation,
                    binding.previewView.display?.rotation ?: Surface.ROTATION_0)
                updateCaptureRotation()
            }
        }
    }

    private fun syncDisplayRotation() {
        val rotation = binding.previewView.display?.rotation ?: Surface.ROTATION_0
        previewUseCase?.targetRotation = rotation
        syncCompositionBounds()
        updateCaptureRotation()
    }

    private enum class StillFrame(val label: String, val proportion: Float) {
        FULL("全屏", 0f), FOUR("4:3", 4f / 3f), WIDE("16:9", 16f / 9f), SQUARE("1:1", 1f)
    }

    private val framePrefs by lazy { getSharedPreferences(CAMERA_PREFERENCES, MODE_PRIVATE) }
    private var stillFrame = StillFrame.FULL
    private fun framedStill() = !videoMode && !ultraSelected && (retroChrome || stillFrame != StillFrame.FULL)
    private fun fixedStill() = framedStill()
    private fun visibleIsFramed() = fixedStill()

    private fun frameSize(w: Int, h: Int): Pair<Int, Int> {
        if (retroChrome) return retroAperture()?.let { it.width() to it.height() } ?: (0 to 0)
        if (!visibleIsFramed() || w <= 0 || h <= 0) return w to h
        val p = if (w >= h) stillFrame.proportion else 1f / stillFrame.proportion
        return minOf(w, (h * p).toInt()).coerceAtLeast(1) to minOf(h, (w / p).toInt()).coerceAtLeast(1)
    }

    private var boundStillViewport: StillViewport? = null
    private val applyChangedStillViewport = Runnable {
        if (camera != null && framedStill() && !shutterGate.busy &&
            currentStillViewport()?.needsRebindComparedTo(boundStillViewport) == true) {
            resumeCameraSession(rebind = true)
        }
    }

    private fun currentStillViewport(): StillViewport? {
        if (!framedStill()) return null
        val (w, h) = frameSize(binding.viewfinderContainer.width, binding.viewfinderContainer.height)
        if (w <= 0 || h <= 0) return null
        return StillViewport(w, h, binding.previewView.display?.rotation ?: Surface.ROTATION_0)
    }

    private fun scheduleStillViewportUpdate() {
        val preview = binding.previewView
        preview.removeCallbacks(applyChangedStillViewport)
        if (currentStillViewport()?.needsRebindComparedTo(boundStillViewport) == true) {
            preview.postDelayed(applyChangedStillViewport, 120L)
        }
    }

    private fun updateStillFraming() {
        val container = binding.viewfinderContainer
        val (w, h) = frameSize(container.width, container.height)
        val lp = binding.previewView.layoutParams as FrameLayout.LayoutParams
        val opening = retroAperture()
        val nextW = opening?.width() ?: if (!retroChrome && visibleIsFramed() && w > 0) w else -1
        val nextH = opening?.height() ?: if (!retroChrome && visibleIsFramed() && h > 0) h else -1
        val gravity = if (opening == null) Gravity.CENTER else Gravity.TOP or Gravity.LEFT
        val x = opening?.let { it.left-container.left } ?: 0
        val y = opening?.let { it.top-container.top } ?: 0
        if (lp.width != nextW || lp.height != nextH || lp.gravity != gravity ||
            lp.leftMargin != x || lp.topMargin != y) {
            lp.width = nextW
            lp.height = nextH
            lp.gravity = gravity
            lp.leftMargin = x
            lp.topMargin = y
            binding.previewView.layoutParams = lp
            // Re-crop the held image with the same new geometry; never scale it non-uniformly.
            previewHold?.layoutParams = FrameLayout.LayoutParams(lp)
        }
        if (retroChrome || fixedStill()) container.setBackgroundColor(Color.BLACK)
        else container.setBackgroundResource(R.color.chrome_bg)
        binding.previewView.clipToOutline = false
        binding.toolbarContrast.visibility = if (!retroChrome && !fixedStill()) View.VISIBLE else View.GONE
        syncCompositionBounds()
    }

    private fun showStillFrames() {
        if (shutterGate.busy || recording != null) return
        if (ultraSelected) {
            showMoonNotice(MoonI18n.tr(this, "请先关闭 2 亿像素，再调整画幅"), Toast.LENGTH_SHORT)
            return
        }
        val entries = StillFrame.entries
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "拍摄画幅"))
            .setSingleChoiceItems(entries.map { it.label }.toTypedArray(), entries.indexOf(stillFrame)) { dialog, index ->
                dialog.dismiss()
                setStillFrame(entries[index])
            }.setNegativeButton(MoonI18n.tr(this, "关闭"), null).showMoonConfirmation(this)
    }

    private fun beginStillAspectTransition(): Boolean {
        if (camera == null || !isCameraViewVisible()) return false
        binding.previewView.removeCallbacks(applyChangedStillViewport)
        awaitingAspectFrame = currentPreviewStamp()
        // Snapshot before changing the crop, then hide the old live buffer before layout.
        holdLivePreview(holdMs = 1_800L, captureDisplayed = true)
        binding.previewView.animate().cancel()
        binding.previewView.alpha = 0f
        cameraStreamReady = false
        return true
    }

    private fun setStillFrame(next: StillFrame) {
        if (next == stillFrame || videoMode || shutterGate.busy ||
            camera != null && !cameraStreamReady) return
        val needsBind = beginStillAspectTransition()
        if (needsBind) Log.i(CAMERA_LOG_TAG, "Still aspect requested: ${stillFrame.label} -> ${next.label}")
        stillFrame = next
        updateGridButton()
        framePrefs.edit().putString("moon_still_frame", next.name).apply()
        updateStillFraming()
        if (needsBind) resumeCameraSession(rebind = true)
    }

    private var captureTimerSec = 0
    private var lastBlockNoticeAt = 0L
    private var lastQualityNoticeAt = 0L
    private var timerRemaining = 0
    private var levelEnabled = false
    private val countdownTick = object : Runnable {
        override fun run() {
            if (!isAppResumed || !isCameraViewVisible() || videoMode || timerRemaining <= 0) {
                cancelCameraCountdown()
                return
            }
            timerRemaining--
            if (timerRemaining == 0) {
                cancelCameraCountdown()
                capturePhoto()
            } else {
                binding.cameraCountdown.text = timerRemaining.toString()
                binding.root.postDelayed(this, 1000L)
            }
        }
    }
    private fun cancelCameraCountdown() {
        binding.root.removeCallbacks(countdownTick)
        timerRemaining = 0
        binding.cameraCountdown.visibility = View.GONE
    }
    private fun runCameraShutter() {
        if (directorOneShot.armed) {
            // 武装时快门只取消一键辅助，不顺带拍照（与取景提示「点此取消」一致）。
            stopDirectorOneShot()
            syncDirectorOverlay()
            showMoonNotice(getString(R.string.moon_director_assist_canceled), Toast.LENGTH_SHORT)
            return
        }
        // 选构图/滤镜面板打开时快门仍可见可点：先收面板再走视频/拍照，
        // 不能被 toggleVideoRecording 的 drawerOpen 守卫静默吞掉（录像中也要能停录）。
        if (drawerOpen) setDrawer(false)
        if (videoMode) { toggleVideoRecording(); return }
        if (timerRemaining > 0) { cancelCameraCountdown(); return }
        if (captureTimerSec == 0) { capturePhoto(); return }
        if (!cameraStreamReady || !isCameraViewVisible() || shutterGate.busy) {
            if (isCameraViewVisible()) blockNotice(
                if (shutterGate.busy) "上一张还在处理，稍等一下" else "相机还没准备好，稍等一下")
            return
        }
        timerRemaining = captureTimerSec
        binding.cameraCountdown.text = timerRemaining.toString()
        binding.cameraCountdown.visibility = View.VISIBLE
        binding.root.postDelayed(countdownTick, 1000L)
    }

    private fun showCompositionPanel() {
        cancelCameraCountdown()
        val ink = getColor(R.color.chrome_fg)
        val day = MoonAppearance.isDay(this)
        val mutedInk = getColor(R.color.muted_white)
        fun chipBackground(selected: Boolean) = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(10f)
            setColor(if (selected) (if (day) 0xffddd0c5.toInt() else 0xff48423d.toInt()) else Color.TRANSPARENT)
        }
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f).roundToInt(), 0, dp(20f).roundToInt(), dp(8f).roundToInt())
        }
        fun row(title: String, items: List<String>, selected: Int, locked: String? = null, choose: (Int) -> Boolean) {
            section.addView(TextView(this).apply {
                text = title; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(mutedInk)
                setPadding(0, dp(11f).roundToInt(), 0, dp(4f).roundToInt())
            })
            val rail = LinearLayout(this).apply { setPadding(dp(3f).roundToInt(),dp(3f).roundToInt(),dp(3f).roundToInt(),dp(3f).roundToInt()) }
            val scroll = android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false; isFillViewport = true
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14f)
                    setColor(if(day) 0xffeee8e3.toInt() else 0xff252529.toInt())
                }
                addView(rail)
            }
            val buttons = items.mapIndexed { index, label ->
                TextView(this).apply {
                    text = label; setTextColor(ink); textSize = 12f; gravity = Gravity.CENTER
                    minWidth = dp(52f).roundToInt()
                    minHeight = dp(48f).roundToInt()
                    isFocusable = locked == null; isClickable = locked == null
                    isEnabled = locked == null
                    isSelected = index == selected
                    setTextColor(if (isSelected) ink else mutedInk)
                    typeface = if(isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    background = chipBackground(isSelected)
                    rail.addView(this, LinearLayout.LayoutParams(-2, -2, 1f))
                    applyControlTouchMotion(this)
                }
            }
            if(locked == null) buttons.forEachIndexed { i, button -> button.setOnClickListener {
                if (choose(i)) buttons.forEachIndexed { j, item ->
                    item.isSelected = i == j
                    item.background = chipBackground(i == j)
                    item.setTextColor(if(i==j) ink else mutedInk)
                    item.typeface = if(i==j) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                }
            } }
            section.addView(scroll)
            if(locked!=null) section.addView(TextView(this).apply {
                text=locked; textSize=12f; setTextColor(mutedInk)
                setPadding(0,dp(5f).roundToInt(),0,0)
            })
        }
        when {
            videoMode -> row(MoonI18n.tr(this, "画幅"),listOf("16:9"),0,"录像画幅固定为 16:9") { false }
            ultraSelected -> row(MoonI18n.tr(this, "画幅"),listOf("全屏","4:3","1:1","16:9"),1,"关闭超高像素后可调整画幅") { false }
            retroChrome -> {
                val ratios=listOf(4f/3f,1f,16f/9f)
                row(MoonI18n.tr(this, "画幅"),listOf("4:3","1:1","16:9"),ratios.indexOf(retroPhotoRatio())) { i ->
                    setRetroPhotoRatio(ratios[i])
                }
            }
            else -> {
                val frames=listOf(StillFrame.FULL,StillFrame.FOUR,StillFrame.SQUARE,StillFrame.WIDE)
                row(MoonI18n.tr(this, "画幅"),frames.map { it.label },frames.indexOf(stillFrame)) { i ->
                    setStillFrame(frames[i]); stillFrame==frames[i]
                }
            }
        }
        val grids = CompositionGrid.entries
        row(MoonI18n.tr(this, "构图线条"), grids.map { it.label }, grids.indexOf(compositionGrid)) { i ->
            setCameraGrid(grids[i]); true
        }
        if (!videoMode) {
            val timers = listOf(0, 3, 10)
            row(MoonI18n.tr(this, "倒计时"), listOf("关闭", "3 秒", "10 秒"), timers.indexOf(captureTimerSec)) { i ->
                captureTimerSec = timers[i]
                framePrefs.edit().putInt("moon_camera_countdown", captureTimerSec).apply()
                true
            }
        }
        section.addView(View(this).apply {
            setBackgroundColor((ink and 0x00ffffff) or 0x23000000)
        },LinearLayout.LayoutParams(-1,dp(1f).roundToInt()).apply {topMargin=dp(15f).roundToInt()})
        section.addView(android.widget.Switch(this).apply {
            text = MoonI18n.tr(this, "水平仪"); setTextColor(ink); isChecked = levelEnabled
            isEnabled = rotationSensor != null
            minHeight = dp(48f).roundToInt()
            setOnCheckedChangeListener { _, value ->
                levelEnabled = value
                framePrefs.edit().putBoolean("moon_camera_level", value).apply()
                updateCameraLevel()
                updateRotationSensorRegistration()
            }
        })
        section.addView(TextView(this).apply {
            text=if(rotationSensor==null) "这台设备未提供所需传感器" else "仅在取景时显示，不写进成片"
            textSize=12f; setTextColor(mutedInk)
        })
        if (!videoMode && !directCapture) section.addView(TextView(this).apply {
            text = MoonI18n.tr(this, "摄影智能")
            textSize = 14f
            minHeight = dp(48f).roundToInt()
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(ink)
            setOnClickListener { compositionSheet?.dismiss(); directorSettings() }
        })
        val scroll = ScrollView(this).apply { addView(section) }
        showMoonCompositionSheet(scroll, ink)
    }

    private var compositionSheet: android.app.Dialog? = null

    private fun showMoonCompositionSheet(scroll: ScrollView, ink: Int) {
        compositionSheet?.dismiss()
        val dialog = android.app.Dialog(this)
        compositionSheet = dialog
        val radius = dp(23f)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadii = floatArrayOf(radius,radius,radius,radius,0f,0f,0f,0f)
                setColor(getColor(R.color.chrome_dialog))
            }
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f).roundToInt(), dp(9f).roundToInt(), dp(16f).roundToInt(), 0)
            addView(TextView(context).apply {
                text = MoonI18n.tr(this, "构图")
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ink)
                maxLines = 2
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = MoonI18n.tr(this, "完成")
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(if ((resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES) 0xffffffff.toInt() else 0xff111111.toInt())
                minWidth = dp(57f).roundToInt()
                minHeight = dp(48f).roundToInt()
                isFocusable = true
                isClickable = true
                setOnClickListener { dialog.dismiss() }
                applyControlTouchMotion(this)
            }, LinearLayout.LayoutParams(-2, -2))
        }
        val collapse=android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_chevron_up)
            rotation=180f
            imageTintList=ColorStateList.valueOf(ink)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription=MoonI18n.tr(this, "收起构图面板")
            setOnClickListener { dialog.dismiss() }
        }
        sheet.addView(collapse,LinearLayout.LayoutParams(dp(58f).roundToInt(),dp(40f).roundToInt()).apply {
            gravity=Gravity.CENTER_HORIZONTAL
        })
        sheet.addView(header)
        scroll.isFillViewport = false
        scroll.clipToPadding = false
        scroll.setPadding(0, 0, 0, dp(10f).roundToInt())
        val cap = (binding.root.height * .72f).roundToInt().coerceAtLeast(dp(170f).roundToInt())
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2).apply { weight = 1f })
        val sized = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val h = View.MeasureSpec.getSize(heightMeasureSpec)
                val limit = if (h == 0) cap else min(h, cap)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }
        sized.addView(sheet, FrameLayout.LayoutParams(-1, -2))
        ViewCompat.setOnApplyWindowInsetsListener(sized) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
            sheet.setPadding(safe.left, 0, safe.right, safe.bottom)
            insets
        }
        dialog.setContentView(sized)
        dialog.setOnDismissListener { if (compositionSheet === dialog) compositionSheet = null }
        dialog.show()
        dialog.window?.apply {
            WindowCompat.setDecorFitsSystemWindows(this, false)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setDimAmount(.15f)
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setLayout(min(resources.displayMetrics.widthPixels, dp(600f).roundToInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
            navigationBarColor = Color.TRANSPARENT
        }
        ViewCompat.requestApplyInsets(sized)
    }

    private fun updateCameraLevel() {
        binding.shutterLevel.visibility = if (levelEnabled && rotationSensor != null && !retroChrome) View.VISIBLE else View.GONE
    }

    private fun applyControlTouchMotion(control: View) {
        control.setOnTouchListener { v, event ->
            if (!motionEnabled() || !v.isEnabled) return@setOnTouchListener false
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val down = event.actionMasked == MotionEvent.ACTION_DOWN
                val scale = if (down) .92f else 1f
                v.animate().cancel()
                v.animate().scaleX(scale).scaleY(scale).setDuration(if (down) 65L else 105L).start()
            }
            false
        }
    }


    private val directorOverlay by lazy { MoonDirectorOverlay(this) }
    private val directorExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var directorStream: androidx.camera.core.ImageAnalysis? = null
    private var directorLivePose: MoonDirectorLivePose? = null
    private val directorFeedback = MoonDirectorFeedbackGate()
    private val directorOneShot = MoonDirectorOneShot()
    private var directorArmVisual: MoonDirectorOneShot.Status = MoonDirectorOneShot.Status.Idle
    private var directorSpeech: MoonDirectorSpeech? = null
    private data class DirectorExposure(val epoch: Long, val signal: MoonDirectorLuma.Signal, val sampled: Long)
    @Volatile private var directorExposure: DirectorExposure? = null
    private val directorArmExpired = Runnable {
        if (directorOneShot.armed) {
            directorOneShot.expire(SystemClock.elapsedRealtime())
            syncDirectorOverlay()
        }
    }
    private fun stopDirectorOneShot() {
        directorOneShot.cancel()
        binding.previewView.removeCallbacks(directorArmExpired)
    }

    private fun canDirectorOneShot(): Boolean = directorPoseKey != null && directorInPhoto() &&
        isAppResumed && !isFinishing && !isDestroyed && hasWindowFocus() &&
        isCameraViewVisible() && cameraStreamReady && camera != null && imageCapture != null &&
        !drawerOpen && !directorSettingsOpen && !settingsOpen && !shutterGate.busy &&
        recording == null && !recordingStopping && !cuePending && !ultraSelected &&
        timerRemaining == 0 && captureTimerSec == 0 && flashMode == ImageCapture.FLASH_MODE_OFF &&
        binding.shutterButton.isEnabled

    private fun armDirectorOneShot() {
        if (!canDirectorOneShot()) {
            showMoonNotice(getString(R.string.moon_director_assist_arm_unavailable), Toast.LENGTH_SHORT)
            return
        }
        stopDirectorOneShot()
        directorSpeech?.stop()
        directorOneShot.arm(SystemClock.elapsedRealtime())
        binding.previewView.postDelayed(directorArmExpired, MoonDirectorOneShot.ARM_MS + 1L)
        syncDirectorOverlay()
    }

    private fun readDirectorInstruction() {
        if (!framePrefs.getBoolean("moon_director_speech", false)) return
        val text = directorPoseMessage() ?: return
        val locale = androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0] ?: Locale.getDefault()
        val speech = directorSpeech ?: MoonDirectorSpeech(this).also { directorSpeech = it }
        speech.start(locale)
        speech.suggest(text, SystemClock.elapsedRealtime())
    }
    private var directorFeedbackTicket = 0L
    private var directorPoseKey: List<Any>? = null
    private var directorPoseInstruction = MoonDirectorPoseDecision.Instruction.UNKNOWN
    private var directorSettingsOpen = false
    private val expireDirectorPose = Runnable {
        val result = directorFeedback.current(directorFeedbackTicket, SystemClock.elapsedRealtime())
        if (result != null && result != directorPoseInstruction) {
            directorPoseInstruction = result
            syncDirectorOverlay()
        }
    }

    private var directorEpoch = 0L
    private var directorLocalFilters = false
    private var directorSignal = MoonDirectorLuma.Signal.UNKNOWN
    private fun directorEnabled() = framePrefs.getBoolean("moon_director_enabled", false)
    private fun normalPhotoMode() = !videoMode && !directCapture
    private fun directorInPhoto() = directorEnabled() && normalPhotoMode()
    private fun directorSelected() = framePrefs.getString("moon_director_template", null)
    private fun directorCurrent(): MoonDirectorTemplate? {
        val id = directorSelected()
        return MoonDirectorTemplate.find(id)
            ?: installedPackGuides.firstOrNull { it.id == id }
            ?: localDirectorReferences.firstOrNull { it.id == id }?.asTemplate()
    }

    private fun syncDirectorReference(id: String?) {
        val wanted = id?.takeIf { selected -> localDirectorReferences.any { it.id == selected } ||
            installedPackGuides.any { it.id == selected && it.usesPackPhoto } }
        if (wanted == directorReferenceRequest.id) return
        val request = directorReferenceRequest.select(wanted)
        directorReferenceBitmap = null
        if (request == null) return
        galleryExecutor.execute {
            val image = runCatching {
                when {
                    request.id.startsWith("pack:") -> directorPackStore.reference(request.id)
                        ?.let { MoonDirectorPackImages.decode(it, 2048)?.bitmap }
                    else -> directorReferences.loadBitmap(request.id)
                }
            }.getOrNull()
            runOnUiThread {
                if (!isFinishing && !isDestroyed && directorReferenceRequest.complete(request, image != null)) {
                    directorReferenceBitmap = image
                    syncDirectorOverlay()
                } else {
                    // This decode has not been drawn; nothing else owns the bitmap.
                    image?.recycle()
                }
            }
        }
    }

    private fun requestDirectorPose(active: Boolean, template: MoonDirectorTemplate?) {
        val view = binding.previewView
        val spec = if (active && directorLivePose != null && !directorSettingsOpen &&
            !drawerOpen && view.width > 0 && view.height > 0)
            DirectorLiveProfiles.supported(template) else null
        val key = spec?.let { listOf(it, usingFrontCamera, view.width, view.height, view.display?.rotation ?: 0) }
        if (key == directorPoseKey) return
        directorPoseKey = key
        stopDirectorOneShot()
        directorSpeech?.stop()
        directorFeedbackTicket = directorFeedback.reset()
        directorPoseInstruction = MoonDirectorPoseDecision.Instruction.UNKNOWN
        view.removeCallbacks(expireDirectorPose)
        directorLivePose?.setRequest(if (key == null) 0L else directorFeedbackTicket)
    }

    private fun acceptDirectorPose(ticket: Long, frame: DirectorPoseFrame) {
        if (ticket != directorFeedbackTicket || directorPoseKey == null || !isAppResumed ||
            !cameraStreamReady || !directorInPhoto() || !isCameraViewVisible() ||
            drawerOpen || directorSettingsOpen || shutterGate.busy) return
        val spec = DirectorLiveProfiles.supported(directorCurrent()) ?: return
        val view = binding.previewView
        if (directorPoseKey != listOf(spec, usingFrontCamera, view.width, view.height, view.display?.rotation ?: 0)) return
        val now = SystemClock.elapsedRealtime()
        val instruction = view.sensorToViewTransform?.let {
            frame.decision(spec, it, view.width, view.height, usingFrontCamera)
        } ?: MoonDirectorPoseDecision.Instruction.UNKNOWN
        val result = directorFeedback.frame(ticket, frame.timeMs, now, instruction) ?: return
        view.removeCallbacks(expireDirectorPose)
        view.postDelayed(expireDirectorPose, (1_201L - (now - frame.timeMs)).coerceAtLeast(1L))
        val lightOk = directorExposure?.let {
            it.epoch == directorEpoch && it.signal == MoonDirectorLuma.Signal.NORMAL && now - it.sampled in 0L..700L
        } == true
        val shot = if (canDirectorOneShot())
            directorOneShot.frame(now, frame.timeMs, result == MoonDirectorPoseDecision.Instruction.READY, lightOk)
        else {
            stopDirectorOneShot()
            MoonDirectorOneShot.Status.Idle
        }
        val changed = directorPoseInstruction != result
        directorPoseInstruction = result
        if (!directorOneShot.armed && shot != MoonDirectorOneShot.Status.Fire && result != MoonDirectorPoseDecision.Instruction.UNKNOWN)
            readDirectorInstruction()
        else if (result == MoonDirectorPoseDecision.Instruction.UNKNOWN) directorSpeech?.stop()
        if (changed || shot != directorArmVisual) syncDirectorOverlay()
        // The capture state changes only on a qualifying fresh pose frame, never from a UI timer.
        if (shot == MoonDirectorOneShot.Status.Fire && canDirectorOneShot()) {
            stopDirectorOneShot()
            capturePhoto(localOnly = true)
        }
    }

    private fun directorPoseMessage(): String? = when (directorPoseInstruction) {
        MoonDirectorPoseDecision.Instruction.LEFT -> getString(R.string.moon_director_assist_left)
        MoonDirectorPoseDecision.Instruction.RIGHT -> getString(R.string.moon_director_assist_right)
        MoonDirectorPoseDecision.Instruction.UP -> getString(R.string.moon_director_assist_up)
        MoonDirectorPoseDecision.Instruction.DOWN -> getString(R.string.moon_director_assist_down)
        MoonDirectorPoseDecision.Instruction.NEARER -> getString(R.string.moon_director_assist_nearer)
        MoonDirectorPoseDecision.Instruction.FARTHER -> getString(R.string.moon_director_assist_farther)
        MoonDirectorPoseDecision.Instruction.ADJUST_POSE -> getString(R.string.moon_director_assist_pose)
        MoonDirectorPoseDecision.Instruction.READY -> getString(R.string.moon_director_assist_ready)
        MoonDirectorPoseDecision.Instruction.UNKNOWN -> null
    }

    private fun resetDirectorAnalysis() {
        directorEpoch++
        directorExposure = null
        stopDirectorOneShot()
        directorSpeech?.stop()
        directorStream?.clearAnalyzer()
        directorStream = null
        requestDirectorPose(false, null)
        directorLivePose?.setRequest(0L)
        directorLivePose = null
        directorSignal = MoonDirectorLuma.Signal.UNKNOWN
        syncDirectorOverlay()
    }

    private fun syncDirectorOverlay() {
        val active = directorInPhoto() && isAppResumed && isCameraViewVisible() && cameraStreamReady
        val guideEnabled = framePrefs.getBoolean("moon_director_show_guide", true)
        // A director toggle or browsing list alone never puts lines into the take.
        val template = if (active && guideEnabled && !drawerOpen && !directorSettingsOpen) directorCurrent() else null
        val p = binding.previewView
        val fitCenter = p.scaleType == androidx.camera.view.PreviewView.ScaleType.FIT_CENTER
        val info = previewUseCase?.resolutionInfo
        val viewBox = MoonDirectorGuideGeometry.Box(p.left.toFloat(),p.top.toFloat(),p.right.toFloat(),p.bottom.toFloat())
        val content = MoonDirectorGuideGeometry.previewContent(viewBox, fitCenter,
            info?.resolution?.width, info?.resolution?.height, info?.rotationDegrees)
        // Live pose rules still use the uncropped View coordinates. In letterbox mode,
        // show the static guide but do not issue pose instructions against the wrong frame.
        // The Activity is portrait-locked; the sensor reports physical landscape.
        val deviceLandscape = cameraTargetRotation == Surface.ROTATION_90 || cameraTargetRotation == Surface.ROTATION_270
        val pilotLandscape = template != null && content != null &&
            !MoonDirectorPortraitPilot.allowsViewfinder(template.id, content.width, content.height, deviceLandscape)
        val live = active && content != null && content == viewBox &&
            (template == null || !MoonDirectorPortraitPilot.contains(template.id))
        requestDirectorPose(live, template)
        syncDirectorReference(template?.id)
        if (directorOverlay.parent == null && template != null) {
            binding.viewfinderContainer.addView(directorOverlay, FrameLayout.LayoutParams(-1, -1))
            p.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> syncDirectorOverlay() }
        }
        if (directorOverlay.parent != null) {
            val previewRect = content?.let { android.graphics.RectF(it.left,it.top,it.right,it.bottom) }
            directorOverlay.update(template.takeIf { previewRect != null && !pilotLandscape }, previewRect, usingFrontCamera,
                framePrefs.getString("moon_director_guide", null) == MoonDirectorPanel.Guide.SKELETON.name,
                directorReferenceBitmap)
        }
        if (directorOneShot.armed && !canDirectorOneShot()) stopDirectorOneShot()
        val armStatus = directorOneShot.visible(SystemClock.elapsedRealtime())
        directorArmVisual = armStatus
        // 取景页零文字：构图描述与短状态都不上屏，怎么拍只在选构图面板详情区显示。
        // 一键辅助武装时保留一块无文字点击区取消（快门按下同样取消），语音引导不动。
        binding.moonDirectorHint.apply {
            text = ""
            background = null
            val cancelable = directorOneShot.armed && active && !drawerOpen
            visibility = if (cancelable) View.VISIBLE else View.GONE
            minHeight = if (cancelable) dp(48f).toInt() else 0
            contentDescription = if (cancelable) MoonI18n.tr(this, "取消姿势快门") else null
            setOnClickListener(if (cancelable) View.OnClickListener {
                stopDirectorOneShot()
                syncDirectorOverlay()
                showMoonNotice(getString(R.string.moon_director_assist_canceled), Toast.LENGTH_SHORT)
            } else null)
            isClickable = cancelable
            isFocusable = cancelable
        }
    }

    private fun directorSettings() {
        directorSettingsOpen = true
        syncDirectorOverlay()
        MoonDirectorSettingsDialog.show(this, !MoonAppearance.isDay(this),
            MoonDirectorSettingsDialog.State(
                enabled = directorEnabled(),
                showGuide = framePrefs.getBoolean("moon_director_show_guide", true),
                guideStyle = MoonDirectorPanel.Guide.entries.firstOrNull {
                    it.name == framePrefs.getString("moon_director_guide", null)
                } ?: MoonDirectorPanel.Guide.OUTLINE,
                recommendations = framePrefs.getBoolean("moon_director_recommend", true),
                photoSuggestions = framePrefs.getBoolean("moon_director_photo_suggestions",false),
                speech = framePrefs.getBoolean("moon_director_speech", false)
            ),
            onDismiss = {
                directorSettingsOpen = false
                syncDirectorOverlay()
            },
            onArmOneShot = { binding.root.postDelayed({ armDirectorOneShot() }, 200L) }
        ) { state ->
            val rebind = state.enabled != directorEnabled()
            val wasSpeech = framePrefs.getBoolean("moon_director_speech", false)
            framePrefs.edit().putBoolean("moon_director_enabled", state.enabled)
                .putBoolean("moon_director_show_guide", state.showGuide)
                .putString("moon_director_guide", state.guideStyle.name)
                .putBoolean("moon_director_recommend", state.recommendations)
                .putBoolean("moon_director_photo_suggestions",state.photoSuggestions)
                .putBoolean("moon_director_speech", state.speech)
                .also { if (!state.enabled) it.remove("moon_director_template") }.apply()
            if (!state.speech) directorSpeech?.stop()
            if (state.speech && !wasSpeech) {
                val locale = androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0]
                    ?: Locale.getDefault()
                val speech = directorSpeech ?: MoonDirectorSpeech(this).also { directorSpeech = it }
                speech.onUnavailable = {
                    showMoonNotice(MoonI18n.tr(this, "这台手机没有可用的离线语音，语音引导不会出声；构图线照常显示"), Toast.LENGTH_LONG)
                }
                speech.start(locale)
            }
            if (!state.enabled) resetDirectorAnalysis()
            if (floatingDirectorZoom != usesFloatingDirectorZoom()) applyAdaptiveFoldLayout()
            if (rebind) resumeCameraSession(rebind = true)
            if (drawerOpen && !videoMode && !directCapture) renderCameraDrawer()
            updateFilterExpandCue()
            syncDirectorOverlay()
            syncDirectorSwitch()
        }
    }

    private fun syncCompositionBounds() {
        val viewfinder = binding.viewfinderContainer
        binding.compositionOverlay.previewBounds = retroAperture()?.let {
            android.graphics.RectF(it).apply { offset(-viewfinder.left.toFloat(),-viewfinder.top.toFloat()) }
        }
        val info = previewUseCase?.resolutionInfo
        val aspect = if (binding.previewView.scaleType == androidx.camera.view.PreviewView.ScaleType.FIT_CENTER && info != null) {
            val size = info.resolution
            if (info.rotationDegrees % 180 == 0) size.width.toFloat() / size.height
            else size.height.toFloat() / size.width
        } else null
        val (framedW, framedH) = frameSize(binding.viewfinderContainer.width, binding.viewfinderContainer.height)
        binding.compositionOverlay.previewAspect = if (fixedStill() && framedW > 0 && framedH > 0)
            framedW.toFloat() / framedH else aspect
        syncDirectorOverlay()
    }

    private fun updateCaptureRotation() {
        val target = sensorTargetRotation ?: binding.previewView.display?.rotation ?: Surface.ROTATION_0
        if (target != cameraTargetRotation) {
            cameraTargetRotation = target
            if (!shutterGate.busy) imageCapture?.targetRotation = target
            if (directorInPhoto() && directorSelected()?.let(MoonDirectorPortraitPilot::contains) == true) {
                syncDirectorOverlay()
            }
        }
        updateStillControlOrientation()
    }

    // 横握时整套相机控件反向旋转保持正向可读：顶栏、镜头/模式、快门行、
    // 相册入口、扣点状态行和各类提示都包括在内，拍照/录像/AI 直出一致。
    private val stillRotationControls by lazy {
        listOf(binding.flashButton, binding.promptQuickButton, binding.qualityButton, binding.gridButton,
            binding.settingsButton, binding.frontCameraButton, binding.shutterFlip, binding.shutterButton,
            binding.importButton, binding.filterHandle, binding.directorSwitchBar, binding.lensUltraWideButton, binding.lensWideButton,
            binding.lensCropButton, binding.quickPresetButton, binding.quickLocalFilmButton,
            binding.colorLookButton, binding.blackAndWhiteLookButton, binding.portraitLookButton,
            binding.directRecipeTitle, binding.moonDirectorHint, binding.zoomGestureHUD,
            binding.rollLoadedPill, binding.focusLockBadge, binding.exposureGestureIndicator,
            binding.cameraCountdown, binding.videoMic, binding.videoTimer)
    }
    private var stillControlDegrees = Float.NaN

    private fun updateStillControlOrientation() {
        val display = binding.previewView.display?.rotation ?: Surface.ROTATION_0
        val degrees = CameraOrientation.controlDegrees(true, cameraTargetRotation, display)
        if (stillControlDegrees == degrees) return
        val first = stillControlDegrees.isNaN()
        stillControlDegrees = degrees
        listOf(binding.lookSelector, binding.captureRow, binding.toolRow, binding.lensSelector)
            .forEach { it.clipChildren = false }
        stillRotationControls.forEach { control ->
            if (first || !motionEnabled()) {
                control.animate().cancel()
                control.rotation = degrees
            } else {
                control.animate().rotation(degrees).setDuration(180L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }
        }
        if (retroChrome) retroShell.setControlRotation(degrees)
    }

    // 状态栏/导航栏图标明暗跟随当前页面背景：日间浅底页（相册/设置/方案库/
    // 结果/导入编辑）用深色图标，取景页与夜间深底用浅色图标。只改明暗，
    // 沉浸隐藏行为不变。页面切换由全局布局监听即时同步，不残留上一页颜色。
    private var lastLightSystemBars: Boolean? = null
    private fun lightSystemBars(): Boolean {
        if (!usesLightChrome()) return false
        return listOf(
            binding.rollTimelineOverlay, binding.settingsOverlay,
            binding.resultOverlay, binding.importEditorOverlay
        ).any { it.visibility == View.VISIBLE }
    }
    private fun updateSystemBarAppearance() {
        val light = lightSystemBars()
        if (light == lastLightSystemBars) return
        lastLightSystemBars = light
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
    private fun hideSystemBars() {
        lastLightSystemBars = null
        updateSystemBarAppearance()
        WindowInsetsControllerCompat(window, binding.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
        // 部分机型在隐藏后会重置图标明暗，下一帧再补一次。
        binding.root.post { lastLightSystemBars = null; updateSystemBarAppearance() }
    }

    private fun configureGestures() {
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                exposureGestureStartIndex = exposureIndex
                lastHapticExposureIndex = exposureIndex
                binding.exposureGestureIndicator.animate().cancel()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                val start = e1 ?: return false
                if (!exposureAvailable || scaleDetector.isInProgress) return false
                val verticalDistance = start.y - e2.y
                val horizontalDistance = abs(start.x - e2.x)
                if (abs(verticalDistance) < dp(14f) || abs(verticalDistance) < horizontalDistance * 1.2f) {
                    return false
                }
                val steps = (verticalDistance / dp(52f)).roundToInt()
                val target = (exposureGestureStartIndex + steps).coerceIn(exposureMin, exposureMax)
                if (target != exposureIndex) {
                    applyExposureIndex(target)
                    if (target != lastHapticExposureIndex) {
                        playHaptic(HapticCue.TICK)
                        lastHapticExposureIndex = target
                    }
                }
                showExposureIndicator()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (drawerOpen) { setDrawer(false); return true }
                focusAt(e.x, e.y, locked = false)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                focusAt(e.x, e.y, locked = true)
            }
        })
        scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                private var gestureZoom = 1f
                private var pinchCamera: Camera? = null
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    pinchCamera = null
                    if (ultraSelected || !cameraStreamReady) return false
                    val active = camera ?: return false
                    val zoom = active.cameraInfo.zoomState.value ?: return false
                    if (zoom.maxZoomRatio <= zoom.minZoomRatio) return false
                    pinchCamera = active
                    gestureZoom = zoom.zoomRatio
                    lastHapticZoomStep = (gestureZoom * 4f).roundToInt()
                    playHaptic(HapticCue.GESTURE_START)
                    return true
                }
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val active = pinchCamera ?: return true
                    if (ultraSelected || !cameraStreamReady || camera !== active) {
                        pinchCamera = null
                        return true
                    }
                    val zoom = active.cameraInfo.zoomState.value ?: return true
                    val target = PreviewFrameGate.pinchTarget(
                        gestureZoom, detector.scaleFactor, zoom.minZoomRatio, zoom.maxZoomRatio
                    ) ?: return true
                    gestureZoom = target
                    lensMode = LensMode.CUSTOM
                    showZoomGesture(active, target)
                    queueGestureZoom(active, target)
                    val hapticStep = (target * 4f).roundToInt()
                    if (hapticStep != lastHapticZoomStep) {
                        playHaptic(HapticCue.TICK)
                        lastHapticZoomStep = hapticStep
                    }
                    return true
                }
                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    if (pinchCamera != null) playHaptic(HapticCue.GESTURE_END)
                    pinchCamera = null
                }
            }
        )
    }

    private fun configureResultGestures() {
        resultScaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var previousX = 0f
            private var previousY = 0f

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (binding.resultImage.drawable == null) return false
                previousX = detector.focusX
                previousY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomResultAround(detector.scaleFactor, previousX, previousY, detector.focusX, detector.focusY)
                previousX = detector.focusX
                previousY = detector.focusY
                return true
            }
        }).apply {
            isQuickScaleEnabled = false
            isStylusScaleEnabled = false
        }
        resultGestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean =
                    binding.resultImage.performClick()

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    playHaptic(HapticCue.SELECT)
                    if (resultScale > VIEWER_REST_ZOOM) setResultZoom(1f, animated = true)
                    else if (binding.resultImage.drawable != null)
                        zoomResultAround(2.5f / resultScale, e.x, e.y, e.x, e.y, animated = true)
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (resultScale <= VIEWER_REST_ZOOM) return false
                    resultTranslationX -= distanceX
                    resultTranslationY -= distanceY
                    clampResultTranslation()
                    applyResultTransform(animated = false)
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    val start = e1 ?: return false
                    if (resultScale > VIEWER_REST_ZOOM) return false
                    val distanceX = e2.x - start.x
                    val distanceY = e2.y - start.y
                    if (abs(distanceX) < dp(64f) || abs(distanceX) < abs(distanceY) * 1.25f) {
                        return false
                    }
                    return moveViewerPhoto(if (distanceX < 0f) 1 else -1)
                }
            }
        )
        installResultAccessibility()
    }

    private fun moveViewerPhoto(delta: Int): Boolean {
        val groups = visibleRollGroups()
        val current = groups.indexOfFirst { group -> group.entries.any { it.value.stableId == viewingId } }
        if (current < 0) return false
        val target = groups.getOrNull(current + delta) ?: return false
        val targetIndex = viewerItems().indexOfFirst { it.stableId == target.cover.value.stableId }
        if (targetIndex < 0) return false
        playHaptic(HapticCue.TICK)
        showPhotoAt(targetIndex)
        return true
    }

    private fun installResultAccessibility() {
        val photo = binding.resultImage
        photo.setOnClickListener {
            val item = currentViewerItem() ?: return@setOnClickListener
            viewerChromeHidden = !viewerChromeHidden
            refreshViewerPresentation(item)
        }
        ViewCompat.replaceAccessibilityAction(photo,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
            "显示或隐藏工具栏") { view, _ -> view.performClick() }
        ViewCompat.addAccessibilityAction(photo, "放大照片") { _, _ ->
            val x = photo.width / 2f
            val y = photo.height / 2f
            if (photo.drawable == null || x <= 0 || y <= 0 || resultScale >= VIEWER_MAX_ZOOM) false
            else {
                zoomResultAround(1.5f, x, y, x, y, animated = true)
                true
            }
        }
        ViewCompat.addAccessibilityAction(photo, "还原照片大小") { _, _ ->
            if (resultScale <= VIEWER_REST_ZOOM) false
            else { setResultZoom(1f, animated = true); true }
        }
        ViewCompat.addAccessibilityAction(photo, "上一张照片") { _, _ -> moveViewerPhoto(-1) }
        ViewCompat.addAccessibilityAction(photo, "下一张照片") { _, _ -> moveViewerPhoto(1) }
        binding.resultOverlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitViewerTitle() }
        binding.resultPosition.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitViewerTitle() }
    }

    private fun fitViewerTitle() {
        val host = binding.resultOverlay
        val width = host.width - host.paddingLeft - host.paddingRight
        if (width <= 0) return
        val endControls = if (binding.resultPosition.visibility == View.VISIBLE) {
            val pos = binding.resultPosition
            (pos.layoutParams as FrameLayout.LayoutParams).marginEnd + pos.measuredWidth + dp(6f).toInt()
        } else if (binding.viewerCoverMenu.visibility == View.VISIBLE) dp(54f).toInt() else 0
        val maxTitle = (width - maxOf(dp(54f).toInt(), endControls) * 2).coerceAtLeast(1)
        if (binding.resultTypeBadge.maxWidth != maxTitle) binding.resultTypeBadge.maxWidth = maxTitle
        val row = binding.viewerRecipeRow
        val margins = row.layoutParams as FrameLayout.LayoutParams
        val end = maxOf(dp(86f).toInt(), endControls)
        if (margins.marginEnd != end) { margins.marginEnd = end; row.layoutParams = margins }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // GestureDetector dispatches confirmed taps through performClick().
    private fun configureResultTouch() {
        var resultMultiTouch = false
        binding.resultImage.setOnTouchListener { view, event ->
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                resultMultiTouch = false
                view.animate().cancel()
                // Capture the live transform if a new gesture interrupts double-tap animation.
                resultScale = view.scaleX
                resultTranslationX = view.translationX
                resultTranslationY = view.translationY
            }
            // Android dispatches child-local coordinates through the inverse of its current view
            // transform. Map back into stable viewport coordinates before tracking either gesture.
            val stable = MotionEvent.obtain(event).apply { transform(view.matrix) }
            if (event.pointerCount > 1 && !resultMultiTouch) {
                resultMultiTouch = true
                val cancelTap = MotionEvent.obtain(stable).apply { this.action = MotionEvent.ACTION_CANCEL }
                resultGestureDetector.onTouchEvent(cancelTap)
                cancelTap.recycle()
            }
            resultScaleDetector.onTouchEvent(stable)
            if (!resultMultiTouch) resultGestureDetector.onTouchEvent(stable)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (resultMultiTouch && resultScale <= VIEWER_REST_ZOOM) setResultZoom(1f, animated = true)
                resultMultiTouch = false
            }
            stable.recycle()
            true
        }
    }


    /** 设置面板懒构建接线：首次打开设置才执行（2026-12-26 卡顿专项）。 */
    private fun wireSettingsUi(panel: MoonSettingsPanel) {
        panel.back.setOnClickListener {
            playHaptic(HapticCue.TAP)
            settingsBack()
        }
        panel.save.setOnClickListener { saveSettings() }
        panel.look.setOnClickListener {
            val looks = PhotoLook.entries
            AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "默认影调"))
                .setSingleChoiceItems(arrayOf("彩色", "黑白", "人像"), looks.indexOf(photoLook)) { dialog, index ->
                    dialog.dismiss()
                    setPhotoLook(looks[index], hapticCue = HapticCue.SELECT)
                    refreshCameraSettingLabels()
                }.setNegativeButton(MoonI18n.tr(this, "关闭"), null).show()
        }
        panel.launchMode.setOnClickListener { showLaunchModeOptions() }
        panel.quality.setOnClickListener { showOriginalCaptureOptions() }
        panel.onRawDualChanged = {
            // RAW_JPEG is a bind-time output format: rebind to apply.
            if (!videoMode && isCameraViewVisible()) bindCamera()
        }
        panel.onNightStrengthChanged = { strength -> applyNightExtensionStrength(strength) }
        panel.aiDirectResolution.setOnClickListener { showAiDirectResolutionOptions() }
        panel.device.setOnClickListener { showDeviceTuning() }
        panel.ultra.setOnClickListener { show200Options() }
        panel.film.setOnClickListener { showCaptureFilmPicker() }
        panel.grid.setOnClickListener {
            showGridOptions()
            refreshCameraSettingLabels()
        }
        panel.photoDestination.setOnClickListener {
            panel.showPhotoDestinationOptions { photoFolderLauncher.launch(null) }
        }
        panel.provider.setOnClickListener { showImageProviders() }
        panel.presets.setOnClickListener {
            gradeDialogs.open(gradePresets.selectedOrNull()?.id ?: "", temporary = false) { refreshGradeLabels() }
        }
        binding.resultProcessingText.setOnClickListener {
            val job = (currentViewerItem() as? ViewerItem.Pending)?.generation
            if (job?.status == GenerationStatus.PAUSED) showPausedJob(job)
        }
        panel.clear.setOnClickListener { removeImageProfile() }
        panel.model.setOnClickListener { chooseProfileModel() }
        panel.newProfile.setOnClickListener { showImageProviders(add = true) }
        panel.verifyProfile.setOnClickListener { verifyImageProfile() }
        panel.activateProfile.setOnClickListener { activateImageProfile(settingsProfile) }
        panel.visionProfile.setOnClickListener { showVisionProfiles() }
        panel.useLocal.setOnClickListener { activateImageProfile(null) }
        panel.cloudMode.setOnClickListener { toggleCloudMode() }
        panel.cloudBalance.setOnClickListener { panel.show(MoonSettingsPanel.Page.CLOUD) }
        panel.cloudModel.setOnClickListener { chooseCloudModel() }
panel.cloudRecharge.setOnClickListener { panel.show(MoonSettingsPanel.Page.CLOUD) }
        panel.help.setOnClickListener {
            playHaptic(HapticCue.TAP)
            panel.show(MoonSettingsPanel.Page.HELP)
        }
        panel.state.isClickable = false
        panel.modern.setOnClickListener { setCameraStyle(false) }
        panel.retro.setOnClickListener { setCameraStyle(true) }
        panel.shoot.setOnClickListener { panel.show(MoonSettingsPanel.Page.SHOOT) }
        panel.develop.setOnClickListener { panel.show(MoonSettingsPanel.Page.DEVELOP) }
        panel.appearance.setOnClickListener { panel.show(MoonSettingsPanel.Page.APPEARANCE) }
        panel.usage.setOnClickListener { updateCostSummary(); panel.show(MoonSettingsPanel.Page.USAGE) }
        panel.service.setOnClickListener { panel.show(MoonSettingsPanel.Page.SERVICE) }
        panel.privacyShortcut.setOnClickListener { panel.show(MoonSettingsPanel.Page.STORAGE) }
        panel.videoPage.setOnClickListener { panel.show(MoonSettingsPanel.Page.VIDEO) }
        panel.retroSound.setOnClickListener {
            val next = !retroSoundsEnabled()
            framePrefs.edit().putBoolean("moon_retro_sounds", next).apply()
            panel.retroSound.value(if (next) "开启" else "关闭")
        }
        panel.retroBodyPage.setOnClickListener {
            panel.selectedRetroBody(retroBody)
            panel.show(MoonSettingsPanel.Page.RETRO_BODY)
        }
        panel.retroBodyRows.forEach { (model, row) -> row.setOnClickListener { chooseRetroBody(model) } }
        panel.videoQuality.setOnClickListener { showVideoQuality() }
        panel.videoMic.setOnClickListener {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package",packageName,null))) }
                .onFailure { showError(MoonI18n.tr(this, "无法打开系统设置"),"请在系统应用设置中检查 Moon 的麦克风权限。") }
        }
        panel.recoverOriginals.setOnClickListener { retryRecoveredOriginals() }
        panel.github.setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/cb8k"))) }
                .onFailure { showMoonNotice(MoonI18n.tr(this, "未找到可打开 GitHub 的浏览器"), Toast.LENGTH_SHORT) }
        }
        panel.about.setOnClickListener { panel.show(MoonSettingsPanel.Page.ABOUT) }
        panel.feedback.setOnClickListener {
            runCatching { startActivity(MoonAbout.feedbackIntent(this)) }
                .onFailure { showMoonNotice(MoonI18n.tr(this, "未找到邮件应用，可直接写信到 ${MoonAbout.FEEDBACK_EMAIL}"), Toast.LENGTH_LONG) }
        }
        panel.issues.setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MoonAbout.ISSUES_URL))) }
                .onFailure { showMoonNotice(MoonI18n.tr(this, "未找到可打开 GitHub 的浏览器"), Toast.LENGTH_SHORT) }
        }
        panel.notices.setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MoonAbout.NOTICES_URL))) }
                .onFailure { showMoonNotice(MoonI18n.tr(this, "未找到可打开 GitHub 的浏览器"), Toast.LENGTH_SHORT) }
        }
        panel.errorReport.setOnClickListener {
            val intent = MoonAbout.feedbackIntent(this).apply {
                putExtra(Intent.EXTRA_SUBJECT, "Moon-Cam 错误报告 ${MoonAbout.versionName(this@MainActivity)}")
                putExtra(Intent.EXTRA_TEXT, MoonErrorLog.reportText(this@MainActivity))
            }
            runCatching { startActivity(intent) }
                .onFailure { showMoonNotice(MoonI18n.tr(this, "未找到邮件应用，可直接写信到 ${MoonAbout.FEEDBACK_EMAIL}"), Toast.LENGTH_LONG) }
        }
        panel.remoteReport.setOnClickListener {
            val next = !MoonErrorLog.remoteOptIn(this)
            MoonErrorLog.setRemoteOptIn(this, next)
            panel.remoteReport.value(if (next) "开启" else "关闭")
            // 开：立刻发累积；关：清掉未发送的累积，之后不再记录/发送。
            if (next) MoonTelemetry.flush(this) else MoonTelemetry.clearPending(this)
            showMoonNotice(if (next) "已开启匿名上报（错误类型与方案计数，不含照片与提示词）" else "已关闭匿名上报，不再发送", Toast.LENGTH_SHORT)
        }
        panel.diagReport.setOnClickListener {
            val next = !MoonDiagUpload.enabled(this)
            MoonDiagUpload.setEnabled(this, next)
            panel.diagReport.value(if (next) "开启" else "关闭")
            if (next) {
                MoonDiagUpload.upload(this, "opt-in", force = true)
                showMoonNotice(MoonI18n.tr(this, "已开启远程诊断（14 天后自动关闭，只传拍摄打点与错误日志）"), Toast.LENGTH_LONG)
            } else showMoonNotice(MoonI18n.tr(this, "已关闭远程诊断，不再上传诊断日志"), Toast.LENGTH_SHORT)
        }
        panel.checkUpdate.setOnClickListener {
            if (BuildConfig.PLAY_BUILD) {
                panel.checkUpdate.note("Updates are delivered through Google Play.")
                return@setOnClickListener
            }
            MoonAppUpdate.checkManually(this) { status ->
                panel.checkUpdate.note(status)
                val pending = MoonAppUpdate.cachedAvailable(this)
                panel.checkUpdate.value(if (pending != null) "● 新版 ${pending.versionName}" else "")
            }
        }
        panel.shareApp.setOnClickListener {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Moon-Cam 月光相机")
                .putExtra(Intent.EXTRA_TEXT, MoonAbout.SHARE_TEXT)
            runCatching { startActivity(Intent.createChooser(intent, "分享 App")) }
                .onFailure { showMoonNotice(MoonI18n.tr(this, "无法打开分享，可用下方复制下载链接"), Toast.LENGTH_SHORT) }
        }
        panel.copyDownloadLink.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Moon-Cam 下载链接", MoonAbout.DOWNLOAD_URL))
            showMoonNotice(MoonI18n.tr(this, "下载链接已复制：${MoonAbout.DOWNLOAD_URL}"), Toast.LENGTH_SHORT)
        }
        panel.day.setOnClickListener { applyAppearance(MoonAppearance.Choice.DAY) }
        panel.night.setOnClickListener { applyAppearance(MoonAppearance.Choice.NIGHT) }
        panel.system.setOnClickListener { applyAppearance(MoonAppearance.Choice.SYSTEM) }
        panel.director.setOnClickListener { directorSettings() }
    }

    private fun configureControls() {
        binding.lookSelector.chooseMode = ::setCameraMode
        binding.lookSelector.allowDrag = ::canSlideCameraMode
        listOf(binding.colorLookButton, binding.blackAndWhiteLookButton, binding.portraitLookButton, binding.toolsLookButton).forEach {
            it.setBackgroundColor(Color.TRANSPARENT)
            it.setShadowLayer(dp(3f),0f,dp(1f),0xb5000000.toInt())
            it.textSize = 14f
        }
        binding.previewView.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                swipeX = event.x
                swipeY = event.y
                swipeSingle = true
                gestureOriginMode = cameraMode()
                movingMode = false
                swipeDrawer = false
                swipeCanOpenDrawer = recording == null && event.y > view.height * .64f
            }
            if (event.pointerCount > 1) {
                if (swipeSingle) {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    gestureDetector.onTouchEvent(cancel)
                    cancel.recycle()
                }
                swipeSingle = false
                swipeDrawer = false
            }
            val dx = event.x - swipeX
            val dy = abs(event.y - swipeY)
            val upward = swipeY - event.y
            if (swipeCanOpenDrawer && swipeSingle && !movingMode && event.actionMasked == MotionEvent.ACTION_MOVE &&
                upward > dp(12f) && upward > abs(dx) * 1.35f) swipeDrawer = true
            if (!swipeDrawer && canSlideCameraMode() && swipeSingle && !scaleDetector.isInProgress &&
                event.actionMasked == MotionEvent.ACTION_MOVE &&
                (movingMode || (abs(dx) > dp(12f) && abs(dx) > dy * 1.5f))) {
                if (!movingMode) {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    gestureDetector.onTouchEvent(cancel)
                    cancel.recycle()
                }
                movingMode = true
                binding.lookSelector.followFinger(gestureOriginMode, dx)
            }
            val finish = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
            if (swipeDrawer && finish) {
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                gestureDetector.onTouchEvent(cancel)
                cancel.recycle()
                if (event.actionMasked == MotionEvent.ACTION_UP && upward > dp(32f) && upward > abs(dx) * 1.3f) setDrawer(true)
                swipeDrawer = false
                hideExposureIndicator()
                return@setOnTouchListener true
            }
            if (swipeSingle && !swipeDrawer && !movingMode && !scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
            if (movingMode && finish) {
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL || !swipeSingle ||
                    !canSlideCameraMode() || abs(dx) < dy * 1.35f
                val target = binding.lookSelector.released(gestureOriginMode, dx, cancelled)
                if (!cancelled && target != cameraMode()) setCameraMode(target) else settleModeStrip()
                movingMode = false
            }
            if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                view.performClick()
                hideExposureIndicator()
            }
            true
        }
        binding.previewView.setOnClickListener { }
        configureResultTouch()
        binding.shutterButton.setOnClickListener { runCameraShutter() }
        listOf(binding.flashButton, binding.promptQuickButton, binding.qualityButton,
            binding.gridButton, binding.settingsButton, binding.shutterFlip).forEach(::applyControlTouchMotion)
        // Move the artwork up 4dp without reducing the 48dp target or moving it above the cutout.
        listOf(binding.flashButton, binding.promptQuickButton, binding.qualityButton,
            binding.gridButton, binding.settingsButton).forEach { v ->
            v.setPaddingRelative(v.paddingStart, v.paddingTop, v.paddingEnd, v.paddingBottom + dp(8f).roundToInt())
        }
        binding.lensUltraWideButton.setOnClickListener { selectLens(LensMode.ULTRA_WIDE) }
        binding.lensWideButton.setOnClickListener { selectLens(LensMode.WIDE) }
        binding.lensCropButton.setOnClickListener { selectLens(LensMode.DETAIL_ZOOM) }
        binding.frontCameraButton.setOnClickListener { toggleCameraFacing() }
        binding.shutterFlip.setOnClickListener { toggleCameraFacing() }
        binding.promptQuickButton.setOnClickListener {
            if (recordingBlocks()) return@setOnClickListener
            if (videoMode) { blockNotice("录像模式下先切回拍照再写提示词"); return@setOnClickListener }
            openQuickPromptEditor()
        }
        binding.qualityButton.setOnClickListener { if (videoMode) showVideoQuality() else showOriginalCaptureOptions() }
        binding.filterHandle.setOnClickListener {
            if (drawerOpen) setDrawer(false) else openCameraHandle()
        }
        binding.filterHandle.installVerticalExpandCue(
            onExpand = ::openCameraHandle,
            onCollapse = { setDrawer(false) },
            onUpwardDrag = ::previewDirectorDrawerDrag,
            canStartUpwardDrag = ::canPreviewDirectorDrawerDrag,
            onUpwardDragEnd = { expand -> if (!expand) cancelDirectorDrawerDrag() }
        )
        configureZoomRail()
        binding.gridButton.setOnClickListener { showCompositionPanel() }
        // settingsUi.director 接线随面板懒构建。
        galleryExecutor.execute {
            val list = runCatching { directorReferences.list() }.getOrDefault(emptyList())
            val packs = runCatching { directorPackStore.guides() }.getOrDefault(emptyList())
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    localDirectorReferences = list
                    installedPackGuides = packs
                    if (drawerOpen && directorInPhoto()) renderCameraDrawer()
                    syncDirectorOverlay()
                }
            }
        }
        binding.flashButton.setOnClickListener { cycleFlash() }
        binding.settingsButton.setOnClickListener {
            playHaptic(HapticCue.TAP)
            showSettings(firstRun = false)
        }
        // 设置接线延后到首次打开设置（wireSettingsUi），启动不构建面板。

        binding.colorLookButton.setOnClickListener {
            setPhotoLook(PhotoLook.COLOR, hapticCue = HapticCue.SELECT)
        }
        binding.blackAndWhiteLookButton.setOnClickListener {
            setPhotoLook(PhotoLook.BLACK_AND_WHITE, hapticCue = HapticCue.SELECT)
        }
        binding.portraitLookButton.setOnClickListener {
            setPhotoLook(PhotoLook.PORTRAIT, hapticCue = HapticCue.SELECT)
        }
        binding.importButton.setOnClickListener {
            playHaptic(HapticCue.TAP)
            openPhotoLibrary()
        }
        binding.foldPreviewPanel.setOnClickListener {
            playHaptic(HapticCue.TAP)
            openPhotoLibrary()
        }
        binding.closeResultButton.setOnClickListener {
            playHaptic(HapticCue.TAP)
            closePhotoViewer()
        }
        binding.quickPresetButton.setOnClickListener { setDrawer(!drawerOpen) }
        binding.quickLocalFilmButton.setOnClickListener { setDrawer(!drawerOpen) }
        binding.videoMic.setOnClickListener {
            if (recording == null) { silentNextVideo = false; renderCameraChrome() }
        }
        binding.viewerVersionsButton.setOnClickListener { showRollVersions() }
        binding.resultTypeBadge.setOnClickListener { showRollVersions() }
        binding.viewerOriginalVersion.setOnClickListener { selectViewerOriginal() }
        binding.viewerLocalVersion.setOnClickListener { activeRollGroup()?.local?.firstOrNull()?.let(::selectViewerVersion) }
        binding.viewerAiVersion.setOnClickListener { activeRollGroup()?.completed?.firstOrNull()?.let(::selectViewerVersion) }
        binding.viewerDevelopButton.setOnClickListener {
            if (showingImportedOriginal) return@setOnClickListener
            val pendingItem = currentViewerItem() as? ViewerItem.Pending
            if (pendingItem != null) {
                // A job in flight must not lock the photo: another recipe can
                // queue behind it (same recipe is still de-duplicated).
                val job = pendingItem.generation
                val project = job.originalGalleryUri?.let(Uri::parse)
                val input = (job.inputUri ?: job.originalGalleryUri)?.let(Uri::parse)
                if (project != null && input != null && canReadPhotoUri(input))
                    showAgentPanel(input, project, browseAll = true)
                else showMoonNotice(MoonI18n.tr(this, "原片暂时不可读，无法再下单"), Toast.LENGTH_SHORT)
                return@setOnClickListener
            }
            val item = currentViewerItem() as? ViewerItem.Saved ?: return@setOnClickListener
            if (isViewerAiResult(item)) {
                showViewerOriginalDevelop(item)
            } else {
                val shown = displayedPhotoUri ?: return@setOnClickListener
                val project = activeRollGroup()?.source?.let(Uri::parse) ?: shown
                showAgentPanel(shown, project, browseAll = true)
            }
        }
        binding.viewerTextEditButton.setOnClickListener { showViewerTextEdit() }
        binding.viewerRepairButton.setOnClickListener { showViewerRepair() }
        binding.viewerSourceOriginalAction.setOnClickListener {
            val item = currentViewerItem() as? ViewerItem.Saved ?: return@setOnClickListener
            if (isViewerAiResult(item)) showViewerOriginalDevelop(item)
        }
        binding.viewerSourceCurrentAction.setOnClickListener { showViewerTextEdit() }
        val photoActionIcons = listOf(
            binding.viewerTextEditButton to "text_edit", binding.viewerDevelopButton to "spark",
            binding.compareResultButton to "layers",
            binding.viewerFilmButton to "tones", binding.shareResultButton to "share",
            binding.deleteResultButton to "trash"
        )
        photoActionIcons.forEach { (action, glyph) ->
            val size = dp(22f).toInt()
            val color = getColor(R.color.chrome_fg)
            val icon = (if (glyph == "text_edit") {
                checkNotNull(ContextCompat.getDrawable(this, R.drawable.moon_viewer_text_edit)).mutate().apply { setTint(color) }
            } else MoonLineIcon(glyph, color)).apply { setBounds(0, 0, size, size) }
            action.setCompoundDrawables(null, icon, null, null)
            action.compoundDrawablePadding = dp(2f).toInt()
            action.setPadding(action.paddingLeft, dp(5f).toInt(), action.paddingRight, dp(4f).toInt())
        }
        binding.viewerCoverMenu.setImageDrawable(MoonLineIcon("more", getColor(R.color.chrome_fg)))
        binding.viewerCoverMenu.contentDescription = getString(R.string.moon_photo_param_options)
        binding.viewerCoverMenu.setOnClickListener { showRecipeCoverMenu() }
        binding.viewerRecipeTitle.setOnClickListener { showRollVersions() }
        binding.viewerRecipeFavorite.setOnClickListener { toggleCurrentRecipeFavorite() }
        binding.closeResultButton.setImageDrawable(MoonLineIcon("back", getColor(R.color.chrome_fg)))
        binding.viewerFilmButton.setOnClickListener { applyViewerLocalFilm() }
        binding.shareResultButton.setOnClickListener { shareResult() }
        binding.deleteResultButton.setOnClickListener { confirmDeleteCurrentPhoto() }
        binding.timelineSwipeSurface.enabledForTabSwipe = {
            binding.rollTimelineOverlay.visibility == View.VISIBLE &&
                binding.resultOverlay.visibility != View.VISIBLE &&
                binding.importEditorOverlay.visibility != View.VISIBLE &&
                (timelineMedia == null || timelineMedia == "video")
        }
        binding.timelineSwipeSurface.onTabSwipe = { direction ->
            val tabs = albumTabs()
            val current = albumTabIndex(tabs)
            AlbumSwipeMotion.adjacent(current, tabs.size, direction)?.let { target ->
                selectAlbumTab(tabs[target], direction)
            }
        }
        binding.timelineCloseButton.setOnClickListener {
            playHaptic(HapticCue.TAP)
            if (albumSelecting || videoSelecting) { exitAlbumSelecting(); return@setOnClickListener }
            if (timelineMedia == "device" && deviceGalleryExitSelection?.invoke() == true)
                return@setOnClickListener
            when(timelineMedia) {
                "player" -> showVideoRoll()
                null -> closeRollTimeline()
                else -> { setTimelineMedia(null); renderRollTimeline() }
            }
        }
        binding.timelineSelectButton.setOnClickListener {
            if (timelineMedia != null || rollFilter.kind != RollFilter.Kind.ORIGINAL) return@setOnClickListener
            if (rollSelecting) {
                finishBurstReview()
            } else {
                AlertDialog.Builder(this).setTitle(R.string.moon_burst_title)
                    .setMessage(R.string.moon_burst_tip)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.moon_burst_start) { _, _ ->
                        if (timelineMedia == null && rollFilter.kind == RollFilter.Kind.ORIGINAL) {
                            selectedSources.clear()
                            rollSelecting = true
                            refreshSelectionControls()
                        }
                    }.showMoonConfirmation(this, forceModern = true)
            }
        }
        binding.timelineDevelopButton.setOnClickListener { confirmBurstReview() }
        binding.albumSelectClose.setOnClickListener { playHaptic(HapticCue.TAP); exitAlbumSelecting() }
        binding.albumSelectAll.setOnClickListener { toggleAlbumSelectAll() }
        binding.albumSelectDelete.setOnClickListener {
            if (videoSelecting) confirmVideoBatchDelete() else confirmAlbumBatchDelete()
        }
        binding.timelineImportButton.setOnClickListener {
            if (timelineMedia == "device") choosePhotoToImport()
            else openDeviceGallery()
        }
        binding.importEditorCloseButton.setOnClickListener { cancelImportEditor() }
        binding.importEditorCloseButton.setImageDrawable(MoonLineIcon("back", getColor(R.color.chrome_fg)))
        binding.importFilmButton.setOnClickListener { editDevicePhotoLocally() }
        binding.importPhotoDetails.setOnClickListener { showDevicePhotoDetails() }
        configureImportPhotoGestures()
        binding.importDevelopButton.setOnClickListener { enqueueImportedPhoto() }
        binding.compareResultButton.setOnClickListener { toggleImportedComparison() }
        binding.timelineQueueButton.setOnClickListener { showQueueOverview() }
        binding.queueStatusDot.setOnClickListener { showQueueOverview() }
        configureDirectorSwitch()
        timelineRecycler
        binding.timelineScroll.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(view: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                updateStickyMonthHeader()
            }
        })

        refreshGradeLabels()
        setPhotoLook(photoLook)
        updateQualityButton()
        updateGridButton()
        updateFlashButton()
        updateSettingsButton()
        updateBudgetIndicator()
    }

    private fun zoomLayoutPx(value: Int) = dp(value.toFloat()).roundToInt()

    private var floatingDirectorZoom = false

    private fun usesFloatingDirectorZoom() =
        directorInPhoto() && !retroChrome && !usesLandscapeControlRail

    private fun applyAdaptiveFoldLayout() {
        val layout = resources.configuration
        val shouldUseFoldLayout = CameraOrientation.wideSplit(layout.screenWidthDp, layout.smallestScreenWidthDp)
        val usePhoneRail = CameraOrientation.phoneRail(layout.orientation == Configuration.ORIENTATION_LANDSCAPE,
            layout.screenWidthDp, layout.screenHeightDp, layout.smallestScreenWidthDp)
        usesLandscapeControlRail = usePhoneRail
        compactRetroDock = retroChrome && RetroFaceGeometry.compactPortrait(layout.screenHeightDp,
            layout.orientation == Configuration.ORIENTATION_LANDSCAPE)
        isFoldLayout = shouldUseFoldLayout
        val constraints = ConstraintSet().apply { clone(baseViewConstraints) }
        val cameraStart = if (shouldUseFoldLayout) R.id.foldDivider else ConstraintSet.PARENT_ID
        listOf(
            R.id.viewfinderContainer,
            R.id.cameraPreviewOverlay,
            R.id.compositionOverlay,
            R.id.captureFlash
        ).forEach { id ->
            constraints.connect(id, ConstraintSet.START, cameraStart, ConstraintSet.END.takeIf {
                shouldUseFoldLayout
            } ?: ConstraintSet.START)
            constraints.connect(id, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        }
        listOf(
            R.id.retroFaceHost,
            R.id.toolbarContrast,
            R.id.toolRow,
            R.id.captureRow,
            R.id.toolCaptureDivider,
            R.id.captureModeDivider,
            R.id.focusLockBadge,
            R.id.zoomGestureHUD
        ).forEach { id ->
            constraints.connect(id, ConstraintSet.START, cameraStart, ConstraintSet.END.takeIf {
                shouldUseFoldLayout
            } ?: ConstraintSet.START)
            constraints.connect(id, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        }

        constraints.clear(R.id.lensSelector, ConstraintSet.START)
        constraints.clear(R.id.lensSelector, ConstraintSet.END)
        listOf(R.id.lensSelector).forEach { id ->
            constraints.clear(id, ConstraintSet.START)
            constraints.connect(
                id,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
                0
            )
        }
        constraints.clear(R.id.lookSelector, ConstraintSet.START)
        constraints.clear(R.id.lookSelector, ConstraintSet.END)
        constraints.connect(
            R.id.lookSelector,
            ConstraintSet.START,
            cameraStart,
            if (shouldUseFoldLayout) ConstraintSet.END else ConstraintSet.START,
            0
        )
        constraints.connect(
            R.id.lookSelector,
            ConstraintSet.END,
            R.id.lensSelector,
            ConstraintSet.START,
            0
        )
        if (usePhoneRail) {
            val rail = R.id.phoneLandscapeDivider
            val parent = ConstraintSet.PARENT_ID
            val start = ConstraintSet.START
            val end = ConstraintSet.END
            val top = ConstraintSet.TOP
            val bottom = ConstraintSet.BOTTOM
            // Two 68dp side controls and a full-width shutter must fit before insets.
            constraints.setGuidelineEnd(rail, dp(210f).roundToInt() + cameraSafe.right)
            constraints.constrainHeight(R.id.toolRow, dp(48f).roundToInt())
            listOf(R.id.viewfinderContainer, R.id.cameraPreviewOverlay, R.id.compositionOverlay, R.id.captureFlash).forEach {
                constraints.clear(it, top)
                constraints.clear(it, bottom)
                constraints.connect(it, top, R.id.toolRow, bottom)
                constraints.connect(it, bottom, parent, bottom)
                constraints.connect(it, end, rail, start)
            }
            listOf(R.id.lensSelector, R.id.lookSelector, R.id.captureRow).forEach {
                constraints.connect(it, start, rail, end)
                constraints.connect(it, end, parent, end)
                constraints.constrainWidth(it, ConstraintSet.MATCH_CONSTRAINT)
            }
            constraints.connect(R.id.focusLockBadge, end, rail, start)
            constraints.connect(R.id.zoomGestureHUD, end, rail, start)
            constraints.clear(R.id.zoomGestureHUD, bottom)
            constraints.connect(R.id.zoomGestureHUD, bottom, parent, bottom, cameraSafe.bottom + dp(14f).roundToInt())
        }
        val top = ConstraintSet.TOP
        val bottom = ConstraintSet.BOTTOM
        val start = ConstraintSet.START
        val end = ConstraintSet.END
        val parent = ConstraintSet.PARENT_ID
        constraints.setMargin(R.id.toolRow, top, cameraSafe.top)
        constraints.setMargin(R.id.toolRow, start, cameraSafe.left)
        constraints.setMargin(R.id.toolRow, end, cameraSafe.right)
        constraints.constrainHeight(R.id.toolbarContrast, cameraSafe.top + dp(104f).roundToInt())
        if (!usePhoneRail) {
            constraints.connect(R.id.lensSelector, start, cameraStart, if (shouldUseFoldLayout) end else start)
            constraints.connect(R.id.lensSelector, end, parent, end, cameraSafe.right)
            constraints.constrainWidth(R.id.lensSelector, ConstraintSet.WRAP_CONTENT)
            constraints.constrainHeight(R.id.lensSelector, dp(44f).roundToInt())
            constraints.connect(R.id.lookSelector, end, parent, end, cameraSafe.right)
            constraints.setMargin(R.id.lookSelector, start, cameraSafe.left)
            constraints.setMargin(R.id.captureRow, start, cameraSafe.left + dp(28f).roundToInt())
            constraints.setMargin(R.id.captureRow, end, cameraSafe.right + dp(28f).roundToInt())
        } else {
            listOf(R.id.lensSelector,R.id.lookSelector,R.id.captureRow).forEach { constraints.setMargin(it, end, cameraSafe.right) }
        }
        // The live view, zoom and mode rail are above the shutter, with the thumb dock
        // on the bottom safe edge. Clear base constraints so no branch reverses this order.
        val dockGap = dp(4f).roundToInt()
        val wasFloating = floatingDirectorZoom
        floatingDirectorZoom = usesFloatingDirectorZoom()
        if (wasFloating != floatingDirectorZoom) {
            listOf(binding.lensUltraWideButton, binding.lensWideButton, binding.lensCropButton).forEach { lens ->
                lensPaint.remove(lens.id)
                setLensSelected(lens, lens.isSelected)
            }
        }
        constraints.clear(R.id.captureRow, bottom)
        constraints.clear(R.id.directRecipeTitle, bottom)
        constraints.clear(R.id.lookSelector, bottom)
        constraints.clear(R.id.lensSelector, bottom)
        constraints.connect(R.id.captureRow, bottom, parent, bottom, max(cameraSafe.bottom, dp(7f).roundToInt()))
        constraints.connect(R.id.directRecipeTitle, bottom, R.id.captureRow, top, dockGap)
        constraints.connect(R.id.lookSelector, bottom, R.id.directRecipeTitle, top, dockGap)
        constraints.connect(R.id.lensSelector, bottom, R.id.lookSelector, top, dockGap)
        // 标题标签贴边小胶囊，单行截断，不挡画面中间。
        constraints.clear(R.id.directRecipeTitle, end)
        constraints.connect(R.id.directRecipeTitle, start,
            if (usePhoneRail) R.id.phoneLandscapeDivider else cameraStart,
            if (usePhoneRail || shouldUseFoldLayout) end else start,
            cameraSafe.left + dp(12f).roundToInt())
        constraints.constrainWidth(R.id.directRecipeTitle, ConstraintSet.WRAP_CONTENT)
        constraints.constrainMaxWidth(R.id.directRecipeTitle, dp(180f).roundToInt())
        if (compactRetroDock) {
            constraints.clear(R.id.filterHandle,start)
            constraints.connect(R.id.filterHandle,end,parent,end,cameraSafe.right+dp(8f).roundToInt())
            constraints.connect(R.id.filterHandle,bottom,R.id.lensSelector,bottom)
            constraints.constrainWidth(R.id.filterHandle,dp(48f).roundToInt())
            constraints.constrainHeight(R.id.filterHandle,dp(44f).roundToInt())
        }
        constraints.clear(R.id.cameraDrawer, bottom)
        constraints.connect(R.id.cameraDrawer, bottom, if (usePhoneRail) R.id.captureRow else R.id.lensSelector, top, dp(6f).roundToInt())
        if (floatingDirectorZoom) {
            val cameraPaneDp = if (shouldUseFoldLayout) layout.screenWidthDp / 2 else layout.screenWidthDp
            val cueWidth = if (cameraPaneDp < 340) 56 else 72
            constraints.connect(R.id.lensSelector, start, R.id.viewfinderContainer, start, cameraSafe.left)
            constraints.connect(R.id.lensSelector, end, R.id.viewfinderContainer, end, cameraSafe.right)
            constraints.connect(R.id.lensSelector, bottom, R.id.lookSelector, top, zoomLayoutPx(18))
            constraints.constrainHeight(R.id.lensSelector, zoomLayoutPx(48))

            constraints.clear(R.id.filterHandle, start)
            constraints.connect(R.id.filterHandle, end, R.id.viewfinderContainer, end, cameraSafe.right + zoomLayoutPx(8))
            constraints.connect(R.id.filterHandle, bottom, R.id.lensSelector, bottom)
            constraints.constrainWidth(R.id.filterHandle, zoomLayoutPx(cueWidth))
            constraints.constrainHeight(R.id.filterHandle, zoomLayoutPx(48))

            // 导演开关与变焦焦距行同线（Otto 2026-12-24）：下移贴齐 lensSelector 底边，
            // 右侧靠在上拉箭头左侧，不压变焦档位与箭头。
            constraints.clear(R.id.directorSwitchBar, bottom)
            constraints.clear(R.id.directorSwitchBar, end)
            constraints.connect(R.id.directorSwitchBar, bottom, R.id.lensSelector, bottom)
            constraints.connect(R.id.directorSwitchBar, end, R.id.filterHandle, start, zoomLayoutPx(2))
            constraints.connect(R.id.zoomGestureHUD, bottom, R.id.lensSelector, top, zoomLayoutPx(4))
            constraints.connect(R.id.cameraDrawer, start, R.id.viewfinderContainer, start, cameraSafe.left + zoomLayoutPx(8))
            constraints.connect(R.id.cameraDrawer, end, R.id.viewfinderContainer, end, cameraSafe.right + zoomLayoutPx(8))
            constraints.connect(R.id.cameraDrawer, bottom, R.id.lookSelector, top, dockGap)
        }
        updateDirectorZoomChrome()
        if (usePhoneRail) {
            constraints.connect(R.id.cameraDrawer,start,R.id.viewfinderContainer,start,cameraSafe.left + dp(8f).roundToInt())
            constraints.connect(R.id.cameraDrawer,end,R.id.viewfinderContainer,end,dp(8f).roundToInt())
            constraints.connect(R.id.cameraDrawer,bottom,parent,bottom,max(cameraSafe.bottom,dp(8f).roundToInt()))
        }
        binding.previewView.scaleType = if (usePhoneRail && !retroChrome) androidx.camera.view.PreviewView.ScaleType.FIT_CENTER
            else androidx.camera.view.PreviewView.ScaleType.FILL_CENTER
        syncCompositionBounds()
        // Do not unbind a working camera (or reset zoom) just because its preview surface changed size.
        for (i in 0 until binding.root.childCount) {
            val child = binding.root.getChildAt(i)
            if (child.id != View.NO_ID) constraints.setVisibilityMode(child.id, ConstraintSet.VISIBILITY_MODE_IGNORE)
        }
        constraints.applyTo(binding.root)
        updateRetroControls()
        binding.foldPreviewPanel.visibility = if (shouldUseFoldLayout) View.VISIBLE else View.GONE
        binding.toolCaptureDivider.visibility = View.GONE
        binding.captureModeDivider.visibility = View.GONE
        updateFoldPreviewPanel()
    }

    private fun configureBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        drawerOpen -> setDrawer(false)
                        recording != null -> stopVideoRecording()
                        binding.importEditorOverlay.visibility == View.VISIBLE -> cancelImportEditor()
                        binding.resultOverlay.visibility == View.VISIBLE && showingImportedOriginal -> {
                            showingImportedOriginal = false
                            currentViewerItem()?.let(::refreshViewerPresentation)
                        }
                        binding.resultOverlay.visibility == View.VISIBLE -> closePhotoViewer()
                        binding.rollTimelineOverlay.visibility == View.VISIBLE &&
                            (albumSelecting || videoSelecting) -> exitAlbumSelecting()
                        binding.rollTimelineOverlay.visibility == View.VISIBLE && timelineMedia == "device" &&
                            deviceGalleryExitSelection?.invoke() == true -> Unit
                        binding.rollTimelineOverlay.visibility == View.VISIBLE && timelineMedia == "player" -> showVideoRoll()
                        binding.rollTimelineOverlay.visibility == View.VISIBLE && timelineMedia != null -> { setTimelineMedia(null); renderRollTimeline() }
                        binding.rollTimelineOverlay.visibility == View.VISIBLE -> closeRollTimeline()
                        settingsOpen -> settingsBack()
                        else -> {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            }
        )
    }

    private fun setPhotoLook(
        look: PhotoLook,
        hapticCue: HapticCue? = null
    ) {
        hapticCue?.let(::playHaptic)
        photoLook = look
        getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PHOTO_LOOK, look.name)
            .apply()
        applyStillPreviewLook()
    }

    private val lensPaint = mutableMapOf<Int, Boolean>()
    private fun setLensSelected(view: TextView, selected: Boolean) {
        if (lensPaint.put(view.id, selected) == selected) return
        view.setTextColor(Color.WHITE)
        view.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        view.setShadowLayer(dp(2f), 0f, dp(1f), 0xa0000000.toInt())
        view.setBackgroundResource(when {
            !selected -> android.R.color.transparent
            floatingDirectorZoom -> R.drawable.moon_director_zoom_selected
            else -> R.drawable.moon103_zoom_ring
        })
        view.isSelected = selected
    }



    private fun applyPreviewLook(look: PhotoLook) {
        val saturation = when (look) {
            PhotoLook.BLACK_AND_WHITE -> 0f
            PhotoLook.COLOR -> 1.08f
            PhotoLook.PORTRAIT -> 1.02f
        }
        val matrix = ColorMatrix().apply { setSaturation(saturation) }
        val contrast = when (look) {
            PhotoLook.BLACK_AND_WHITE -> 1.12f
            PhotoLook.COLOR -> 1.08f
            PhotoLook.PORTRAIT -> 1.045f
        }
        val offset = 128f * (1f - contrast)
        val redScale = when (look) {
            PhotoLook.PORTRAIT -> 1f
            else -> 1.015f
        }
        val blueScale = when (look) {
            PhotoLook.PORTRAIT -> 1f
            else -> 0.985f
        }
        val warmOffset = when (look) {
            PhotoLook.PORTRAIT -> 0f
            else -> 1.5f
        }
        matrix.postConcat(
            ColorMatrix(
                floatArrayOf(
                    contrast * redScale, 0f, 0f, 0f, offset + warmOffset,
                    0f, contrast, 0f, 0f, offset,
                    0f, 0f, contrast * blueScale, 0f, offset - warmOffset,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        binding.previewView.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        binding.previewView.setLayerPaint(paint)
        binding.cameraPreviewOverlay.strength = when (look) {
            PhotoLook.BLACK_AND_WHITE -> 0.78f
            PhotoLook.COLOR -> 0.62f
            PhotoLook.PORTRAIT -> 0.34f
        }
        binding.previewView.invalidate()
    }

    private fun updateQualityButton() {
        val control = binding.qualityButton
        control.contentDescription = if (ultraSelected) MoonI18n.tr(this, "200 MP 原片") else MoonI18n.tr(this, "原片模式：") + MoonI18n.tr(this, captureProfile.label) +
            if (captureProfile.requestsHighResolution && standardResolutionOnly) MoonI18n.tr(this, "，当前回退标准分辨率") else ""
        control.imageTintList = ColorStateList.valueOf(retroPaletteOrNull()?.ink ?: Color.WHITE)
        control.setBackgroundResource(android.R.color.transparent)
    }

    private fun showOriginalCaptureOptions() {
        if (!binding.shutterButton.isEnabled) return
        if (ultraSelected) { show200Options(); return }
        val options = OriginalCaptureProfile.entries
        val notes = listOf(
            "日常使用，弱光时尝试系统夜景，支持时输出 Ultra HDR",
            "优先系统人像虚化；本机虚化时融合长边上限 4096，原片按融合结果保存",
            "三档包围曝光融合，逆光大光比更稳（稍慢）；融合长边上限 3072，原片按融合结果保存",
            "静态、光线足时优先尝试更高像素",
            "优先系统夜景；本机多帧合并时长边上限 4096，原片按合并结果保存",
            "动作、街拍；减少快门等待"
        )
        val fallback = when {
            captureProfile.requestsHighResolution && standardResolutionOnly -> " · 当前标准分辨率"
            captureProfile == OriginalCaptureProfile.LOW_LIGHT && activeExtensionMode != ExtensionMode.NIGHT &&
                camera != null -> " · 系统夜景未启用"
            else -> ""
        }
        val dialog = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "原片拍摄$fallback"))
            .setMessage(if (directorEnabled())
                "自动/人像/弱光/高细节档会占用系统画质管线，实时姿势、语音引导和一键辅助在这些档位下暂停（构图线照常显示）；高动态/抓拍档可同时用。"
                else null)
            .setSingleChoiceItems(options.mapIndexed { i, item -> "${item.label} · ${notes[i]}" }.toTypedArray(),
                options.indexOf(captureProfile)) { picker, index ->
                picker.dismiss()
                val chosen = options[index]
                val changed = captureProfile != chosen
                if (!changed && !(chosen.requestsHighResolution && standardResolutionOnly)) return@setSingleChoiceItems
                captureProfile = chosen
                getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE)
                    .edit().putString(KEY_ORIGINAL_CAPTURE, chosen.name).apply()
                standardResolutionOnly = false
                suppressExtensionsForRecovery = false
                previewRecoveryAttempts = 0
                pendingNightExtension = null
                binding.root.removeCallbacks(applyPendingNightExtension)
                updateQualityButton()
                refreshCameraSettingLabels()
                if (isCameraViewVisible()) {
                    holdLivePreview()
                    resumeCameraSession(rebind = true)
                }
            }.setNegativeButton(MoonI18n.tr(this, "关闭"), null)
        lastOriginalInfo?.let { image ->
            dialog.setNeutralButton(MoonI18n.tr(this, "最近原片")) { _, _ ->
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "最近一张原片"))
                    .setMessage(MoonI18n.tr(this, "${image.width} × ${image.height} 像素\n") +
                        "JPEG · ${String.format(Locale.US, "%.2f", image.bytes / 1048576.0)} MB\n\n" +
                        MoonI18n.tr(this, "这是手机保存的原片尺寸，不是 AI 输出尺寸。"))
                    .setPositiveButton(MoonI18n.tr(this, "知道了"), null).showMoonConfirmation(this, forceModern = settingsOpen)
            }
        }
        dialog.showMoonConfirmation(this, forceModern = settingsOpen)
    }

    private fun disableHighResolutionForSession() {
        if (standardResolutionOnly) return
        standardResolutionOnly = true
        activeHighResolutionRequest = false
        updateQualityButton()
        refreshCameraSettingLabels()
        showMoonNotice(MoonI18n.tr(this, "当前镜头的高分辨率模式不稳定，已回退标准分辨率"), Toast.LENGTH_LONG)
    }

    private fun showGridOptions() {
        val choices = CompositionGrid.entries
        val builder = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "构图线条"))
            .setSingleChoiceItems(choices.map { "${it.label} · ${it.note}" }.toTypedArray(), choices.indexOf(compositionGrid)) { dialog, i ->
                setCameraGrid(choices[i])
                dialog.dismiss()
            }.setNegativeButton(MoonI18n.tr(this, "关闭"), null)
        builder.showMoonConfirmation(this, forceModern = settingsOpen)
    }

    private fun setCameraGrid(grid: CompositionGrid) {
        compositionGrid = grid
        framePrefs.edit().putString("composition_grid", grid.name)
            .putBoolean(KEY_GRID_ENABLED, overlayEnabled).apply()
        binding.compositionOverlay.grid = grid
        updateGridButton()
        refreshCameraSettingLabels()
    }

    private fun updateGridButton() {
        binding.gridButton.setBackgroundResource(android.R.color.transparent)
        binding.gridButton.imageTintList = ColorStateList.valueOf(retroPaletteOrNull()?.ink ?: Color.WHITE)
        binding.gridButton.contentDescription = MoonI18n.tr(this, "构图，网格：") + MoonI18n.tr(this, compositionGrid.label) + if (videoMode || retroChrome) "" else MoonI18n.tr(this, "，画幅：") + MoonI18n.tr(this, stillFrame.label)
    }

    private fun showCaptureFilmPicker() {
        showCaptureFilmSelector(photoFilm(), filmExecutor) { choice ->
            rememberCameraFilm(video = false, film = choice)
            applyStillPreviewLook()
            refreshCameraSettingLabels()
            refreshGradeLabels()
            updateBudgetIndicator()
            val note = if (photoFilm() == null) "本地滤镜已关闭，使用原有冲洗模式"
                else "普通拍摄保存原片和本地副本，不自动上传"
            showMoonNotice(note, Toast.LENGTH_SHORT)
        }
    }

    private fun enqueueLocalFilm(source: Uri, film: LocalFilmRecipe, strength: Int, dateImprint: String? = null) {
        if (pendingFilmSaves.get() >= 3) {
            showMoonNotice(MoonI18n.tr(this, "滤镜队列已满，本张只保存原片，可到相册再处理"), Toast.LENGTH_LONG)
            return
        }
        pendingFilmSaves.incrementAndGet()
        val task = Runnable {
            val result = runCatching { LocalFilmRenderer.save(applicationContext, source, film, strength, dateImprint) }
            pendingFilmSaves.decrementAndGet()
            runOnUiThread {
                if (!isDestroyed) {
                    if (result.isSuccess) loadPhotoLibrary()
                    else showMoonNotice(MoonI18n.tr(this, "滤镜副本未保存，原片仍在"), Toast.LENGTH_LONG)
                }
            }
        }
        runCatching { filmExecutor.execute(task) }.onFailure {
            pendingFilmSaves.decrementAndGet()
            showMoonNotice(MoonI18n.tr(this, "滤镜副本未保存，原片仍在"), Toast.LENGTH_LONG)
        }
    }

    private fun refreshUltraSettingsRow() {
        val show = ultraSupport != null && !ultraFailedThisSession
        settingsUi.ultra.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            settingsUi.ultra.value(if (ultraSelected) "已开启 · 仅原片" else "关闭")
        }
    }

    private fun disable200(reason: String? = null) {
        if (reason != null) ultraFailedThisSession = true
        ultraSelected = false
        activeUltraCameraX = false
        updateQualityButton()
        refreshCameraSettingLabels()
        updateBudgetIndicator()
        if (reason != null && !isDestroyed) showMoonNotice(reason, Toast.LENGTH_LONG)
    }

    private fun show200Options() {
        if (maxPixelShot != null || !binding.shutterButton.isEnabled || ultraFailedThisSession) return
        val support = ultraSupport ?: return
        val note = MoonI18n.tr(this, "系统报告 ${support.jpeg.width} × ${support.jpeg.height}。仅用后置 1×，默认关闭；本次会话开启时只存原片，不自动冲洗。文件更大、拍摄可能更慢。")
        val latest = lastOriginalInfo?.let { MoonI18n.tr(this, "\n\n最近原片：${it.width} × ${it.height}") }.orEmpty()
        val dialog = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "2 亿像素 · 200 MP")).setMessage(note + latest)
            .setNeutralButton(MoonI18n.tr(this, "查看检测")) { _, _ ->
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "200 MP 能力检测"))
                    .setMessage("${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n" +
                        (ultraInspection?.summary()?.let { MoonI18n.tr(this, it) } ?: MoonI18n.tr(this, "未检测到可读的后置主摄能力，请先回到取景页。")))
                    .setPositiveButton(MoonI18n.tr(this, "关闭"), null).show()
            }.setNegativeButton(MoonI18n.tr(this, "关闭"), null)
        if (ultraSelected) dialog.setPositiveButton(MoonI18n.tr(this, "关闭 200 MP")) { _, _ ->
            disable200()
            if (isCameraViewVisible()) bindCamera()
        } else dialog.setPositiveButton(MoonI18n.tr(this, "本次开启")) { _, _ ->
            ultraSelected = true
            pendingRearLens = LensMode.WIDE
            usingFrontCamera = false
            forceStandardCamera = false
            flashMode = ImageCapture.FLASH_MODE_OFF
            updateFlashButton()
            updateQualityButton()
            refreshCameraSettingLabels()
            updateBudgetIndicator()
            if (isCameraViewVisible()) bindCamera()
        }
        dialog.show()
    }

    private fun showDeviceTuning() {
        val options = DeviceTuning.entries
        val rows = listOf(MoonI18n.tr(this, "自动识别")) + options.map { MoonI18n.tr(this, it.label) }
        val active = manualTuning?.let { options.indexOf(it) + 1 } ?: 0
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "设备适配"))
            .setSingleChoiceItems(rows.toTypedArray(), active) { dialog, index ->
                dialog.dismiss()
                val choice = options.getOrNull(index - 1)
                if (choice == manualTuning) return@setSingleChoiceItems
                val edit = getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE).edit()
                if (choice == null) edit.remove(KEY_DEVICE_TUNING) else edit.putString(KEY_DEVICE_TUNING, choice.name)
                if (!edit.commit()) {
                    showMoonNotice(MoonI18n.tr(this, "未能保存设备适配"), Toast.LENGTH_SHORT)
                    return@setSingleChoiceItems
                }
                manualTuning = choice
                deviceTuning = choice ?: detectedTuning
                suspendDeviceSizes = false
                standardResolutionOnly = false
                suppressExtensionsForRecovery = false
                previewRecoveryAttempts = 0
                pendingRearLens = LensMode.WIDE
                forceStandardCamera = false
                cameraProvider?.let(::updateRearCameraCapabilities)
                refreshCameraSettingLabels()
            }
            .setNeutralButton(MoonI18n.tr(this, "查看说明")) { _, _ ->
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "设备适配说明"))
                    .setMessage(MoonI18n.tr(this, "系统型号：${Build.MODEL}\n当前：${deviceTuning.label}\n\n") +
                        MoonI18n.tr(this, "三星档优先 2×；魅族 20 和 vivo X300 档优先识别系统可调用的 3×，摄像头及画质仍按系统实际能力。vivo X300 支持国行 V2509A 和国际版 V2515 的自动识别，不包含 X300 Pro。仅在系统开放 200 MP 时显示对应选项。"))
                    .setPositiveButton(MoonI18n.tr(this, "知道了"), null).showMoonConfirmation(this, forceModern = true)
            }.setNegativeButton(MoonI18n.tr(this, "关闭"), null).showMoonConfirmation(this, forceModern = true)
    }

    private fun restoreCameraPreferences() {
        val preferences = getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE)
        compositionGrid = CompositionGrid.fromSaved(preferences.getString("composition_grid", null),
            preferences.getBoolean(KEY_GRID_ENABLED, false))
        val savedDevice = preferences.getString(KEY_DEVICE_TUNING, null)
        manualTuning = DeviceTuning.entries.firstOrNull { it.name == savedDevice }
        deviceTuning = DeviceTuning.selected(savedDevice, detectedTuning)
        captureProfile = OriginalCaptureProfile.fromSaved(preferences.getString(KEY_ORIGINAL_CAPTURE, null))
        captureFilm = LocalFilmRecipe.entries.firstOrNull { it.name == preferences.getString("capture_local_film", null) }
        videoFilm = LocalFilmRecipe.entries.firstOrNull { it.name == preferences.getString("moon20_video_film", null) }
        photoLook = when (val savedLook = preferences.getString(KEY_PHOTO_LOOK, null)) {
            "STUDIO" -> PhotoLook.PORTRAIT
            "TATTOO", "FILM" -> PhotoLook.COLOR
            else -> runCatching {
                PhotoLook.valueOf(savedLook ?: PhotoLook.COLOR.name)
            }.getOrDefault(PhotoLook.COLOR)
        }
        binding.compositionOverlay.grid = compositionGrid
        captureTimerSec = framePrefs.getInt("moon_camera_countdown", 0).takeIf { it in listOf(0, 3, 10) } ?: 0
        levelEnabled = framePrefs.getBoolean("moon_camera_level", false)
        binding.shutterLevel.enabledLevel = true
        updateCameraLevel()
    }

    private fun updateRotationSensorRegistration() {
        sensorManager.unregisterListener(this)
        if (!isAppResumed || !isCameraViewVisible()) return
        rotationSensor?.takeIf { levelEnabled }?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        lightSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    private fun cycleFlash() {
        if (ultraSelected || maxPixelShot != null) {
            showMoonNotice(MoonI18n.tr(this, "200 MP 模式不使用闪光灯"), Toast.LENGTH_SHORT)
            return
        }
        val activeCamera = camera
        val hasFlash = activeCamera?.cameraInfo?.hasFlashUnit() == true
        if (!hasFlash) {
            playHaptic(HapticCue.REJECT)
            showMoonNotice(MoonI18n.tr(this, "当前镜头不支持闪光灯。"), Toast.LENGTH_SHORT)
            return
        }
        if (videoMode) {
            val turnOn = activeCamera.cameraInfo.torchState.value != androidx.camera.core.TorchState.ON
            val request = activeCamera.cameraControl.enableTorch(turnOn)
            request.addListener({
                if (camera !== activeCamera || !videoMode) return@addListener
                if (runCatching { request.get() }.isSuccess) {
                    updateFlashButton(torchOn = turnOn)
                } else showMoonNotice(MoonI18n.tr(this, "本镜头无法切换补光"), Toast.LENGTH_SHORT)
            }, ContextCompat.getMainExecutor(this))
            return
        }
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        playHaptic(
            if (flashMode == ImageCapture.FLASH_MODE_OFF) {
                HapticCue.TOGGLE_OFF
            } else {
                HapticCue.TOGGLE_ON
            }
        )
        imageCapture?.flashMode = flashMode
        updateFlashButton()
        updateRetroControls()
    }

    private fun updateFlashButton(torchOn: Boolean? = null) {
        if (videoMode) {
            val active = torchOn ?: (camera?.cameraInfo?.torchState?.value == androidx.camera.core.TorchState.ON)
            binding.flashButton.apply {
                setImageResource(if (active) R.drawable.ph_lightning else R.drawable.ph_lightning_slash)
                setBackgroundColor(Color.TRANSPARENT)
                contentDescription = MoonI18n.tr(this, if (active) "补光已开启" else "补光已关闭")
                imageTintList = ColorStateList.valueOf(retroPaletteOrNull()?.ink ?: Color.WHITE)
                imageAlpha = 255
            }
            return
        }
        binding.flashButton.setImageResource(
            when (flashMode) {
                ImageCapture.FLASH_MODE_AUTO -> R.drawable.ph_lightning_a
                ImageCapture.FLASH_MODE_ON -> R.drawable.ph_lightning
                else -> R.drawable.ph_lightning_slash
            }
        )
        binding.flashButton.setBackgroundResource(android.R.color.transparent)
        binding.flashButton.imageTintList = ColorStateList.valueOf(retroPaletteOrNull()?.ink ?: Color.WHITE)
        binding.flashButton.imageAlpha = 255
        binding.flashButton.contentDescription = MoonI18n.tr(this, when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> "自动闪光"
            ImageCapture.FLASH_MODE_ON -> "开启闪光"
            else -> "关闭闪光"
        })
    }

    private fun requestCameraIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
            requestNotificationPermissionIfNeeded()
        } else {
            if (framePrefs.getBoolean("camera_permission_returned", false) &&
                !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) showCameraPermissionError()
            else permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun startCamera() {
        if (cameraProvider != null) {
            resumeCameraSession()
            return
        }
        if (cameraInitializationInProgress) return
        cameraInitializationInProgress = true
        firstCameraFrameStartedAt = SystemClock.elapsedRealtime()
        val mainExecutor = ContextCompat.getMainExecutor(this)
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = runCatching { providerFuture.get() }
                .onFailure {
                    cameraInitializationInProgress = false
                    Log.e(CAMERA_LOG_TAG, "Camera provider initialization failed", it)
                    if (isAppResumed) {
                        showError(MoonI18n.tr(this, "相机不可用"), "无法启动相机，请确认相机权限，并关闭其他占用相机的应用。")
                    }
                }
                .getOrNull() ?: return@addListener
            if (isDestroyed || isFinishing) return@addListener
            cameraProvider = provider
            updateRearCameraCapabilities(provider)
            cameraInitializationInProgress = false
            updateRotationSensorRegistration()
            resumeCameraSession()
            binding.previewView.post {
                if (isDestroyed || isFinishing) return@post
                val extensionsFuture = runCatching { ExtensionsManager.getInstanceAsync(this, provider) }
                    .getOrNull() ?: return@post
                extensionsFuture.addListener({
                    extensionsManager = runCatching { extensionsFuture.get() }
                        .onFailure { Log.w(CAMERA_LOG_TAG, "OEM extensions unavailable", it) }
                        .getOrNull()
                    if (!isDestroyed && !isFinishing) logExtensionSupport()
                }, mainExecutor)
            }
        }, mainExecutor)
    }

    private fun syncScreenOrientation() {
        // Keep the whole Activity portrait; rotate the still controls in place separately.
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private val cameraResumeBatch = MoonCameraResumeBatch()
    private val applyPendingCameraResume = Runnable {
        val rebind = cameraResumeBatch.take() ?: return@Runnable
        if (!isAppResumed || !isCameraViewVisible() || shutterGate.busy || maxPixelShot != null) return@Runnable
        if (cameraProvider == null) startCamera()
        else if (rebind || camera == null || (if (videoMode) videoCapture == null else imageCapture == null)) bindCamera()
    }

    private fun resumeCameraSession(rebind: Boolean = false) {
        syncScreenOrientation()
        if (!isAppResumed || !isCameraViewVisible() || maxPixelShot != null) return
        if (cameraInitializationInProgress) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        if (cameraResumeBatch.offer(rebind) && !binding.previewView.post(applyPendingCameraResume)) {
            cameraResumeBatch.clear()
        }
    }

    private fun stopCameraSession() {
        binding.previewView.removeCallbacks(applyPendingCameraResume)
        cameraResumeBatch.clear()
        clearFocusFeedback()
        clearPendingRecordingStart()
        resetDirectorAnalysis()
        binding.previewView.removeCallbacks(applyChangedStillViewport)
        awaitingAspectFrame = null
        boundStillViewport = null
        stopVideoRecording()
        cameraStreamReady = false
        previewRecoveryEpoch++
        cancelPreviewRecovery()
        binding.previewView.animate().cancel()
        binding.previewView.alpha = 0f
        clearHeldPreview()
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        camera?.cameraInfo?.cameraState?.removeObservers(this)
        binding.previewView.previewStreamState.removeObservers(this)
        previewUseCase?.setSurfaceProvider(null)
        cameraProvider?.unbindAll()
        videoEffect?.close()
        videoEffect = null
        videoCapture = null
        previewUseCase = null
        imageCapture = null
        camera = null
    }

    private fun isCameraViewVisible(): Boolean =
        binding.resultOverlay.visibility != View.VISIBLE &&
            binding.rollTimelineOverlay.visibility != View.VISIBLE &&
            binding.importEditorOverlay.visibility != View.VISIBLE &&
            binding.settingsOverlay.visibility != View.VISIBLE

    private fun schedulePreviewRecovery(delayMs: Long, reason: String) {
        if (!isAppResumed || videoMode || !isCameraViewVisible() ||
            previewRecoveryAttempts >= MAX_PREVIEW_RECOVERY_ATTEMPTS) return
        val dueAt = SystemClock.elapsedRealtime() + delayMs
        val current = pendingPreviewRetry
        if (current != null && current.epoch == previewRecoveryEpoch && current.camera === camera &&
            current.preview === previewUseCase && current.dueAt <= dueAt) return
        Log.w(CAMERA_LOG_TAG, "Scheduling preview recovery: $reason")
        pendingPreviewRetry = PreviewRetry(previewRecoveryEpoch, camera, previewUseCase, dueAt)
        binding.root.removeCallbacks(recoverPreview)
        binding.root.postDelayed(recoverPreview, delayMs)
    }

    private var previewHold: ImageView? = null
    private var awaitingAspectFrame: PreviewFrameGate.Stamp? = null

    private fun currentPreviewStamp(): PreviewFrameGate.Stamp? {
        val view = binding.previewView
        val texture = (0 until view.childCount).asSequence().map(view::getChildAt)
            .filterIsInstance<android.view.TextureView>().firstOrNull()?.surfaceTexture ?: return null
        val timestamp = texture.timestamp
        return timestamp.takeIf { it > 0L }?.let { PreviewFrameGate.Stamp(texture, it) }
    }

    private val expirePreviewHold = Runnable { clearHeldPreview() }

    private fun holdLivePreview(holdMs: Long = 1_000L, captureDisplayed: Boolean = false) {
        if (!cameraStreamReady || previewHold != null || !isCameraViewVisible()) return
        val preview = binding.previewView
        val longEdge = max(preview.width, preview.height)
        if (longEdge < 1) return
        val bitmap = runCatching {
            if (captureDisplayed) {
                // PreviewView's public snapshot includes its rotation and crop, unlike a raw texture.
                val displayed = preview.bitmap ?: return@runCatching null
                val scale = minOf(1f, 480f / max(displayed.width, displayed.height))
                if (scale == 1f) displayed else try {
                    android.graphics.Bitmap.createScaledBitmap(displayed,
                        max(1, (displayed.width * scale).toInt()),
                        max(1, (displayed.height * scale).toInt()), true)
                } finally {
                    displayed.recycle()
                }
            } else {
                val texture = (0 until preview.childCount).map(preview::getChildAt)
                    .filterIsInstance<android.view.TextureView>().firstOrNull()
                if (texture?.isAvailable != true) return@runCatching null
                val scale = minOf(1f, 480f / longEdge)
                texture.getBitmap(max(1, (texture.width * scale).toInt()), max(1, (texture.height * scale).toInt()))
            }
        }.getOrNull() ?: return
        val hold = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageBitmap(bitmap)
        }
        previewHold = hold
        val source = preview.layoutParams as FrameLayout.LayoutParams
        binding.viewfinderContainer.addView(hold, FrameLayout.LayoutParams(source))
        binding.root.postDelayed(expirePreviewHold, holdMs)
    }

    private fun clearHeldPreview(current: Camera? = null) {
        val hold = previewHold ?: return
        if (current != null) {
            binding.root.postDelayed({
                if (camera === current && cameraStreamReady && previewHold === hold) clearHeldPreview()
            }, 64L)
            return
        }
        binding.root.removeCallbacks(expirePreviewHold)
        binding.viewfinderContainer.removeView(hold)
        hold.setImageDrawable(null)
        previewHold = null
    }

    private fun bindCamera() {
        if (!isAppResumed || !isCameraViewVisible() || maxPixelShot != null || shutterGate.busy || recording != null) return
        val provider = cameraProvider ?: return
        clearFocusFeedback()
        holdLivePreview()
        updateStillFraming()
        applyStillPreviewLook()
        previewRecoveryEpoch++
        cancelPreviewRecovery()
        resetDirectorAnalysis()
        if (videoMode) { bindVideoCamera(provider); return }
        videoCapture = null
        val oldEffect = videoEffect
        videoEffect = null
        binding.previewView.animate().cancel()
        binding.previewView.alpha = 0f
        // Include any last queued old-aspect buffer before detaching its use case.
        awaitingAspectFrame?.let { previous -> awaitingAspectFrame = currentPreviewStamp() ?: previous }
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        camera?.cameraInfo?.cameraState?.removeObservers(this)
        binding.previewView.previewStreamState.removeObservers(this)
        previewUseCase?.setSurfaceProvider(null)
        cameraStreamReady = false
        activeUltraCameraX = ultraSelected && ultraSupport?.maxPixelMode == false
        // Compat profile: a device that hung before starts at the level
        // that worked, instead of hanging again on every first shot.
        val compatLevel = MoonCaptureCompat.level(this, captureProfile, usingFrontCamera)
        activeCompatLevel = compatLevel
        activeHighResolutionRequest = !ultraSelected && captureProfile.requestsHighResolution &&
            !standardResolutionOnly && compatLevel < MoonCaptureCompat.LEVEL_SAFE
        activeDeviceSizes = !suspendDeviceSizes && deviceTuning != DeviceTuning.GENERIC &&
            compatLevel < MoonCaptureCompat.LEVEL_SAFE
        val config = OriginalCameraConfig(captureProfile, activeHighResolutionRequest,
            if (activeDeviceSizes) deviceTuning else DeviceTuning.GENERIC, activeUltraCameraX,
            stillWidthCap = if (activeUltraCameraX) null
                else MoonCaptureCompat.stillWidthCap(compatLevel),
            forceMinLatency = MoonCaptureCompat.forceMinLatency(compatLevel))
        val preview = config.preview(binding.previewView.display?.rotation ?: Surface.ROTATION_0).also {
            it.surfaceProvider = binding.previewView.surfaceProvider
        }
        previewUseCase = preview
        imageCapture = null

        val accessory = if (usingFrontCamera) null else accessoryFor(pendingRearLens)
        activeAccessory = accessory
        val baseSelector = if (usingFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
            else accessory?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA
        val (preferredSelector, preferredMode) = resolveOemCameraSelector(baseSelector)
        // Ultra HDR is off by default on ALL devices (Meizu/Flyme stalls
        // still capture with it; other HALs are unproven). Only a device
        // with a proven Ultra HDR capture may enable it.
        val ultraHdrSupported = !activeUltraCameraX &&
            compatLevel == MoonCaptureCompat.LEVEL_FULL &&
            MoonCaptureCompat.ultraHdrProven(this, captureProfile, usingFrontCamera) &&
            Build.VERSION.SDK_INT >= 34 && runCatching {
                val info = baseSelector.filter(provider.availableCameraInfos).firstOrNull()
                info != null && ImageCapture.getImageCaptureCapabilities(info)
                    .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
            }.getOrDefault(false)
        // ZSL / RAW_JPEG capability gates (2026-12-24): compat FULL only,
        // single-frame profiles only, never stacked on an OEM extension.
        // Unsupported or degraded devices keep the exact previous pipeline.
        val boundInfo = runCatching {
            baseSelector.filter(provider.availableCameraInfos).firstOrNull()
        }.getOrNull()
        val singleFrameProfile = captureProfile == OriginalCaptureProfile.AUTO ||
            captureProfile == OriginalCaptureProfile.ACTION
        val zslSupported = !activeUltraCameraX && singleFrameProfile &&
            preferredMode == ExtensionMode.NONE &&
            compatLevel == MoonCaptureCompat.LEVEL_FULL &&
            flashMode == ImageCapture.FLASH_MODE_OFF &&
            runCatching { boundInfo?.isZslSupported == true }.getOrDefault(false)
        val rawJpegSupported = !activeUltraCameraX && singleFrameProfile &&
            preferredMode == ExtensionMode.NONE &&
            compatLevel == MoonCaptureCompat.LEVEL_FULL &&
            MoonCaptureQuality.rawDualEnabled(this) && boundInfo != null &&
            runCatching {
                ImageCapture.getImageCaptureCapabilities(boundInfo)
                    .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
            }.getOrDefault(false)
        activeZsl = zslSupported && !rawJpegSupported
        activeRawJpeg = rawJpegSupported
        var newCapture = config.capture(cameraTargetRotation, flashMode,
            withExtension = preferredMode != ExtensionMode.NONE,
            ultraHdr = ultraHdrSupported && preferredMode == ExtensionMode.NONE && !rawJpegSupported,
            zsl = activeZsl, rawJpeg = rawJpegSupported,
            tuneQuality = compatLevel == MoonCaptureCompat.LEVEL_FULL)

        // SAFE/MINIMAL: plain two-stream bind, no ViewPort group and no
        // director analysis stream — stream-combination hangs are a
        // classic OEM failure and the minimal pipeline must avoid them.
        val requestedStillViewport = if (compatLevel >= MoonCaptureCompat.LEVEL_SAFE) null
            else currentStillViewport()
        fun bindStill(selector: CameraSelector, allowDirector: Boolean): Camera {
            val frame = requestedStillViewport
            fun bind(analysis: androidx.camera.core.ImageAnalysis?): Camera {
                if (frame == null) return if (analysis == null) provider.bindToLifecycle(this, selector, preview, newCapture)
                    else provider.bindToLifecycle(this, selector, preview, newCapture, analysis)
                val viewport = androidx.camera.core.ViewPort.Builder(
                    android.util.Rational(frame.width, frame.height), frame.rotation
                ).setScaleType(androidx.camera.core.ViewPort.FILL_CENTER).build()
                val group = androidx.camera.core.UseCaseGroup.Builder().setViewPort(viewport)
                    .addUseCase(preview).addUseCase(newCapture)
                if (analysis != null) group.addUseCase(analysis)
                return provider.bindToLifecycle(this, selector, group.build())
            }
            if (!allowDirector || compatLevel >= MoonCaptureCompat.LEVEL_SAFE ||
                !directorInPhoto() || ultraSelected || activeHighResolutionRequest) return bind(null)
            val ticket = directorEpoch
            val analyzer = androidx.camera.core.ImageAnalysis.Builder()
                .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                    .setResolutionStrategy(androidx.camera.core.resolutionselector.ResolutionStrategy(
                        android.util.Size(640,480),
                        androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )).build())
                .build()
            val livePose = if (DirectorPoseFactory.available) {
                MoonDirectorLivePose(directorExecutor, { DirectorPoseFactory.create(applicationContext) }) { request, frame ->
                    binding.root.post { if (ticket == directorEpoch) acceptDirectorPose(request, frame) }
                }
            } else null
            analyzer.setAnalyzer(directorExecutor, MoonDirectorAnalysis(
                analyzePose = { livePose?.onFrame(it) },
                observeSample = { signal, sampled -> directorExposure = DirectorExposure(ticket, signal, sampled) }
            ) { signal ->
                binding.root.post {
                    if (ticket == directorEpoch && directorInPhoto() && isAppResumed && isCameraViewVisible()) {
                        directorSignal = signal
                        syncDirectorOverlay()
                    }
                }
            })
            return try {
                bind(analyzer).also {
                    directorStream = analyzer
                    directorLivePose = livePose
                }
            } catch (cannotShare: IllegalArgumentException) {
                analyzer.clearAnalyzer()
                provider.unbind(preview, newCapture, analyzer)
                Log.i(CAMERA_LOG_TAG, "Director analysis unavailable for this stream combination; static guides remain")
                bind(null)
            }
        }
        try {
            provider.unbindAll()
            oldEffect?.close()
            val boundCamera = try {
                bindStill(preferredSelector, preferredMode == ExtensionMode.NONE).also {
                    activeExtensionMode = preferredMode
                }
            } catch (extensionError: Exception) {
                if (preferredMode == ExtensionMode.NONE && !activeZsl && !activeRawJpeg) throw extensionError
                if (preferredMode == ExtensionMode.NONE) {
                    // ZSL/RAW bind rejected despite advertised support:
                    // fall back to the plain pipeline instead of no camera.
                    Log.w(CAMERA_LOG_TAG, "ZSL/RAW bind failed; using standard pipeline", extensionError)
                    provider.unbindAll()
                    activeZsl = false
                    activeRawJpeg = false
                    newCapture = config.capture(cameraTargetRotation, flashMode,
                        withExtension = false, ultraHdr = ultraHdrSupported)
                    bindStill(baseSelector, true).also { activeExtensionMode = ExtensionMode.NONE }
                } else {
                Log.w(
                    CAMERA_LOG_TAG,
                    "OEM ${extensionModeName(preferredMode)} bind failed; using standard pipeline",
                    extensionError
                )
                provider.unbindAll()
                activeZsl = false
                activeRawJpeg = false
                newCapture = config.capture(cameraTargetRotation, flashMode, withExtension = false, ultraHdr = ultraHdrSupported)
                bindStill(baseSelector, true).also { activeExtensionMode = ExtensionMode.NONE }
                }
            }
            boundStillViewport = requestedStillViewport
            imageCapture = newCapture
            camera = boundCamera
            boundCamera.let { boundCamera ->
                Log.i(
                    CAMERA_LOG_TAG,
                    "Bound ${if (usingFrontCamera) "front" else "rear"} camera with " +
                        extensionModeName(activeExtensionMode)
                )
                configureExposure(boundCamera)
                if (activeExtensionMode == ExtensionMode.NIGHT) {
                    applyNightExtensionStrength(MoonCaptureQuality.nightStrength(this))
                }
                boundCamera.cameraInfo.cameraState.observe(this) { state ->
                    state.error?.takeIf { camera === boundCamera && previewUseCase === preview }?.let { error ->
                        schedulePreviewRecovery(
                            CAMERA_ERROR_RECOVERY_DELAY_MS,
                            "CameraX error ${error.code}"
                        )
                    }
                }
                boundCamera.cameraInfo.zoomState.observe(this) { state ->
                    minZoomRatio = state.minZoomRatio
                    maxZoomRatio = state.maxZoomRatio
                    // Late capability discovery: if the bound standard rear
                    // camera reports a wider min zoom than the init probe
                    // saw, a logical ultra-wide exists after all.
                    if (!usingFrontCamera && activeAccessory == null &&
                        RearZoom.isUltra(state.minZoomRatio) &&
                        state.minZoomRatio < standardRearMinZoomRatio - 0.01f) {
                        standardRearMinZoomRatio = state.minZoomRatio
                        rearUltraWideAvailable = true
                        MoonCaptureTrace.log(this, "lens-capabilities-late",
                            "rearMinZoom=" + state.minZoomRatio)
                        syncZoomShortcuts()
                    }
                    if (usingFrontCamera) {
                        updateFrontCameraSelection()
                    } else {
                        updateLensSelection(state.zoomRatio)
                    }
                }
                if (usingFrontCamera) {
                    updateFrontCameraSelection()
                } else {
                    boundCamera.cameraInfo.zoomState.value?.let { state ->
                        minZoomRatio = state.minZoomRatio
                        maxZoomRatio = state.maxZoomRatio
                    }
                    applyRearLens(boundCamera, pendingRearLens)
                }
            }
            val previewGateStarted = SystemClock.elapsedRealtime()
            val verifyStillFrame = object : Runnable {
                override fun run() {
                    val view = binding.previewView
                    if (camera !== boundCamera || previewUseCase !== preview || !isCameraViewVisible() ||
                        view.previewStreamState.value != androidx.camera.view.PreviewView.StreamState.STREAMING) return
                    if (boundCamera.cameraInfo.cameraState.value?.error != null) {
                        schedulePreviewRecovery(CAMERA_ERROR_RECOVERY_DELAY_MS, "active CameraX error during stream notification")
                        return
                    }
                    if (!PreviewFrameGate.isFresh(awaitingAspectFrame, currentPreviewStamp())) {
                        // Allow CameraX and TextureView to replace the previous session image.
                        if (SystemClock.elapsedRealtime() - previewGateStarted < PREVIEW_RECOVERY_DELAY_MS)
                            view.postDelayed(this, 32L)
                        return
                    }
                    if (awaitingAspectFrame != null) {
                        awaitingAspectFrame = null
                        Log.i(CAMERA_LOG_TAG, "Still aspect frame accepted: ${stillFrame.label}")
                    }
                    cameraStreamReady = true
                    val covered = previewHold != null
                    if (covered) {
                        // The first new aspect-correct buffer goes behind the snapshot. Avoid
                        // revealing a partly transparent preview when the hold is removed.
                        binding.previewView.animate().cancel()
                        binding.previewView.alpha = 1f
                    }
                    clearHeldPreview(boundCamera)
                    firstCameraFrameStartedAt?.let {
                        Log.i(CAMERA_LOG_TAG, "Camera provider request to first frame: ${SystemClock.elapsedRealtime() - it} ms")
                        firstCameraFrameStartedAt = null
                    }
                    syncCompositionBounds()
                    updateRetroControls()
                    cancelPreviewRecovery()
                    previewRecoveryAttempts = 0
                    if (!covered) binding.previewView.animate()
                        .alpha(1f)
                        .setDuration(if (motionEnabled()) 140L else 0L)
                        .start()
                }
            }
            binding.previewView.previewStreamState.observe(this) { state ->
                if (camera !== boundCamera || previewUseCase !== preview) return@observe
                binding.previewView.removeCallbacks(verifyStillFrame)
                when (state) {
                    androidx.camera.view.PreviewView.StreamState.STREAMING -> verifyStillFrame.run()
                    androidx.camera.view.PreviewView.StreamState.IDLE -> {
                        cameraStreamReady = false
                        schedulePreviewRecovery(PREVIEW_RECOVERY_DELAY_MS, "stream remained idle")
                    }
                }
            }
            schedulePreviewRecovery(PREVIEW_RECOVERY_DELAY_MS, "waiting for first frame")
        } catch (error: Exception) {
            if (activeUltraCameraX) {
                disable200("当前系统不能同时开启 200 MP 和预览，已回到常规拍摄")
                bindCamera()
                return
            }
            if (activeHighResolutionRequest) {
                disableHighResolutionForSession()
                bindCamera()
                return
            }
            if (activeDeviceSizes) {
                suspendDeviceSizes = true
                bindCamera()
                return
            }
            if (accessory != null) {
                if (pendingRearLens == LensMode.ULTRA_WIDE) rearAuxUltra = null else rearAuxDetail = null
                rearUltraWideAvailable = rearAuxUltra != null || RearZoom.isUltra(standardRearMinZoomRatio)
                rearDetailZoomAvailable = deviceTuning.hasShortcut(rearAuxDetail != null, standardRearMaxZoomRatio)
                syncZoomShortcuts()
                if ((pendingRearLens == LensMode.ULTRA_WIDE && !rearUltraWideAvailable) ||
                    (pendingRearLens == LensMode.DETAIL_ZOOM && !rearDetailZoomAvailable)) {
                    pendingRearLens = LensMode.WIDE
                    forceStandardCamera = false
                    showMoonNotice(MoonI18n.tr(this, "该镜头无法打开，已返回广角"), Toast.LENGTH_SHORT)
                }
                bindCamera()
                return
            }
            schedulePreviewRecovery(CAMERA_ERROR_RECOVERY_DELAY_MS, error.message ?: "bind failure")
            if (previewRecoveryAttempts >= MAX_PREVIEW_RECOVERY_ATTEMPTS) {
                showError(MoonI18n.tr(this, "相机不可用"), "无法打开该镜头，请重试或切换镜头。")
            }
        }
    }

    /** Push night-extension strength to the bound camera if supported. */
    private fun applyNightExtensionStrength(strength: Int) {
        val bound = camera ?: return
        val manager = extensionsManager ?: return
        runCatching {
            val info = manager.getCameraExtensionsInfo(bound.cameraInfo)
            if (info.isExtensionStrengthAvailable) {
                manager.getCameraExtensionsControl(bound.cameraControl)
                    ?.setExtensionStrength(strength.coerceIn(0, 100))
                MoonCaptureTrace.log(this, "night-strength", "value=" + strength)
            }
        }
    }

    private fun resolveOemCameraSelector(
        baseSelector: CameraSelector
    ): Pair<CameraSelector, Int> {
        // AUTO dim-light night extension (2026-12-24): trial only at
        // compat FULL on non-Meizu20 hardware; a hang degrades the ladder
        // to PLAIN, which bans extensions for this profile from then on.
        val autoNightTrial = captureProfile == OriginalCaptureProfile.AUTO &&
            nightExtensionRequested && !MoonCaptureCompat.isMeizu20() &&
            MoonCaptureCompat.level(this, captureProfile, usingFrontCamera) ==
                MoonCaptureCompat.LEVEL_FULL
        if (ultraSelected || forceStandardCamera || suppressExtensionsForRecovery ||
            (!captureProfile.usesDeviceExtensions && !autoNightTrial)) {
            return baseSelector to ExtensionMode.NONE
        }
        // A device whose extension hung once never gets it again for this
        // profile; the compat profile remembers across restarts.
        if (MoonCaptureCompat.level(this, captureProfile, usingFrontCamera) >=
            MoonCaptureCompat.LEVEL_PLAIN) {
            return baseSelector to ExtensionMode.NONE
        }
        val manager = extensionsManager ?: return baseSelector to ExtensionMode.NONE
        val preferredModes = buildList {
            // Only the explicit feature extension, never AUTO/HDR: those
            // are the modes that accept takePicture and never call back
            // on Flyme-class HALs. If NIGHT/BOKEH is unavailable the
            // profile runs plain (multi-frame stack covers low light).
            if (captureProfile == OriginalCaptureProfile.PORTRAIT) {
                add(ExtensionMode.BOKEH)
            } else if (captureProfile.wantsNight(nightExtensionRequested)) {
                add(ExtensionMode.NIGHT)
            }
        }
        preferredModes.forEach { mode ->
            if (runCatching { manager.isExtensionAvailable(baseSelector, mode) }.getOrDefault(false)) {
                return manager.getExtensionEnabledCameraSelector(baseSelector, mode) to mode
            }
        }
        return baseSelector to ExtensionMode.NONE
    }

    private fun updateRearCameraCapabilities(provider: ProcessCameraProvider) {
        val rearCameraInfo = runCatching {
            CameraSelector.DEFAULT_BACK_CAMERA
                .filter(provider.availableCameraInfos)
                .firstOrNull()
        }.getOrNull()
        val zoomState = rearCameraInfo?.zoomState?.value
        ultraInspection = rearCameraInfo?.let { info ->
            runCatching { Camera2CameraInfo.from(info).cameraId }.getOrNull()?.let { UltraCaptureSupport.inspect(this, it) }
        }
        ultraSupport = ultraInspection?.support
        if (ultraSelected && ultraSupport == null) disable200()
        refreshUltraSettingsRow()

        // zoomState can still be null at provider-init time on some OEMs
        // (Flyme included), which used to hide a logical ultra-wide for
        // the whole session. CONTROL_ZOOM_RATIO_RANGE is the authoritative
        // public-API lower bound; take whichever reports wider.
        val rangeMin = if (Build.VERSION.SDK_INT >= 30) rearCameraInfo?.let { info ->
            runCatching {
                Camera2CameraInfo.from(info).getCameraCharacteristic(
                    android.hardware.camera2.CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE
                )?.lower
            }.getOrNull()
        } else null
        standardRearMinZoomRatio = minOf(zoomState?.minZoomRatio ?: 1f, rangeMin ?: 1f)
        standardRearMaxZoomRatio = zoomState?.maxZoomRatio ?: 1f
        fun focalToSensorWidth(info: androidx.camera.core.CameraInfo): Float? = runCatching {
            val camera2 = Camera2CameraInfo.from(info)
            val focal = camera2.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.filter { it.isFinite() && it > 0f }?.minOrNull() ?: return@runCatching null
            val width = camera2.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
                ?.takeIf { it.isFinite() && it > 0f } ?: return@runCatching null
            focal / width
        }.getOrNull()
        val baseline = rearCameraInfo?.let(::focalToSensorWidth)
        val candidates = provider.availableCameraInfos.mapNotNull { info ->
            runCatching {
                // Some OEMs report lensFacing=null for physical auxiliary
                // cameras; fall back to the Camera2 characteristic.
                val facing = info.lensFacing ?: runCatching {
                    Camera2CameraInfo.from(info).getCameraCharacteristic(
                        android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                }.getOrNull()
                if (info === rearCameraInfo || facing != CameraSelector.LENS_FACING_BACK) null
                else {
                    val native = info.intrinsicZoomRatio
                    val optical = baseline?.let { primary -> focalToSensorWidth(info)?.div(primary) }
                    val ratio = if (!native.isFinite() || native <= 0f || abs(native - 1f) < .001f) optical ?: native else native
                    AccessoryLens(info.cameraSelector, ratio)
                }
            }.getOrNull()
        }
        rearAuxUltra = if (RearZoom.isUltra(standardRearMinZoomRatio)) null
            else candidates.filter { RearZoom.isUltra(it.intrinsic) }.minByOrNull { it.intrinsic }
        rearAuxDetail = candidates.filter { deviceTuning.isNearbyLens(it.intrinsic) }
            .minByOrNull { abs(deviceTuning.zoomShortcut - it.intrinsic) }
        rearUltraWideAvailable = rearAuxUltra != null || RearZoom.isUltra(standardRearMinZoomRatio)
        rearDetailZoomAvailable = deviceTuning.hasShortcut(rearAuxDetail != null, standardRearMaxZoomRatio)
        MoonCaptureTrace.log(this, "lens-capabilities",
            "rearMinZoom=" + standardRearMinZoomRatio + " rearMaxZoom=" + standardRearMaxZoomRatio +
                " auxUltra=" + rearAuxUltra?.intrinsic + " auxDetail=" + rearAuxDetail?.intrinsic +
                " cameras=" + provider.availableCameraInfos.size +
                " ultraAvailable=" + rearUltraWideAvailable)
        syncZoomShortcuts()
        if (!rearUltraWideAvailable && pendingRearLens == LensMode.ULTRA_WIDE ||
            !rearDetailZoomAvailable && pendingRearLens == LensMode.DETAIL_ZOOM) pendingRearLens = LensMode.WIDE
    }

    private fun syncZoomShortcuts() {
        ultraShortcut = rearAuxUltra?.intrinsic ?: standardRearMinZoomRatio
        // Unavailable ultra-wide stays visible but greyed: a missing/dead
        // button reads as a bug, a greyed one with a tap explanation
        // reads as a system limit (some OEMs never expose the lens to
        // third-party apps).
        val ultraUsable = rearUltraWideAvailable &&
            !(videoMode && videoAuxUltraFailed && rearAuxUltra != null)
        binding.lensUltraWideButton.text = if (rearUltraWideAvailable)
            String.format(Locale.US, "%.1f×", ultraShortcut) else "0.5×"
        binding.lensUltraWideButton.contentDescription =
            if (ultraUsable) "超广角 ${binding.lensUltraWideButton.text}"
            else "超广角，系统未向第三方开放"
        // 焦段动态生成（1.5.25 审计）：无超广/长焦就不显示对应档，不留灰按钮误导。
        binding.lensUltraWideButton.visibility = if (rearUltraWideAvailable) View.VISIBLE else View.GONE
        binding.lensUltraWideButton.isEnabled = ultraUsable
        binding.lensUltraWideButton.alpha = if (ultraUsable) 1f else 0.35f
        binding.lensUltraDivider.visibility = binding.lensUltraWideButton.visibility
        binding.lensCropButton.visibility = if (rearDetailZoomAvailable) View.VISIBLE else View.GONE
        binding.lensThreeDivider.visibility = binding.lensCropButton.visibility
        binding.lensWideButton.contentDescription = MoonI18n.tr(this, "广角 1 倍")
        binding.lensCropButton.text = deviceTuning.shortcutLabel()
        binding.lensCropButton.contentDescription = if (rearAuxDetail != null) MoonI18n.tr(this, "${deviceTuning.shortcutLabel()}，优先使用可用镜头")
            else MoonI18n.tr(this, "${deviceTuning.shortcutLabel()} 系统变焦")
    }

    private fun logExtensionSupport() {
        val manager = extensionsManager ?: return
        listOf(
            "rear" to CameraSelector.DEFAULT_BACK_CAMERA,
            "front" to CameraSelector.DEFAULT_FRONT_CAMERA
        ).forEach { (label, selector) ->
            val supported = listOf(
                ExtensionMode.AUTO,
                ExtensionMode.HDR,
                ExtensionMode.NIGHT,
                ExtensionMode.BOKEH,
                ExtensionMode.FACE_RETOUCH
            ).filter { mode ->
                runCatching { manager.isExtensionAvailable(selector, mode) }.getOrDefault(false)
            }.joinToString { extensionModeName(it) }
            Log.i(CAMERA_LOG_TAG, "OEM extensions $label: ${supported.ifBlank { "none" }}")
        }
    }

    private fun extensionModeName(mode: Int): String = when (mode) {
        ExtensionMode.AUTO -> "AUTO"
        ExtensionMode.HDR -> "HDR"
        ExtensionMode.NIGHT -> "NIGHT"
        ExtensionMode.BOKEH -> "BOKEH"
        ExtensionMode.FACE_RETOUCH -> "FACE_RETOUCH"
        else -> "STANDARD"
    }

    private fun configureExposure(boundCamera: Camera) {
        val state = boundCamera.cameraInfo.exposureState
        exposureMin = state.exposureCompensationRange.lower
        exposureMax = state.exposureCompensationRange.upper
        exposureIndex = state.exposureCompensationIndex.coerceIn(exposureMin, exposureMax)
        exposureStep = state.exposureCompensationStep.toFloat()
        exposureAvailable = exposureMax > exposureMin && exposureStep > 0f
        updateExposureLabel()
    }

    private fun applyExposureIndex(index: Int) {
        exposureIndex = index.coerceIn(exposureMin, exposureMax)
        camera?.cameraControl?.setExposureCompensationIndex(exposureIndex)
        updateExposureLabel()
    }

    private fun updateExposureLabel() {
        val ev = exposureIndex * exposureStep
        val value = if (abs(ev) < 0.05f) "0.0" else String.format(Locale.US, "%+.1f", ev)
        binding.exposureGestureIndicator.text = "EV  $value"
    }

    private fun showExposureIndicator() {
        binding.exposureGestureIndicator.apply {
            animate().cancel()
            visibility = View.VISIBLE
            alpha = 1f
        }
    }

    private fun hideExposureIndicator() {
        if (binding.exposureGestureIndicator.visibility != View.VISIBLE) return
        binding.exposureGestureIndicator.animate()
            .alpha(0f)
            .setStartDelay(450)
            .setDuration(180)
            .withEndAction { binding.exposureGestureIndicator.visibility = View.GONE }
            .start()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun playHaptic(cue: HapticCue, target: View = binding.root) {
        val feedback = when (cue) {
            HapticCue.TAP -> HapticFeedbackConstants.VIRTUAL_KEY
            HapticCue.SELECT -> HapticFeedbackConstants.CONTEXT_CLICK
            HapticCue.TICK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            HapticCue.TOGGLE_ON -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.TOGGLE_ON
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }
            HapticCue.TOGGLE_OFF -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.TOGGLE_OFF
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            HapticCue.CONFIRM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.VIRTUAL_KEY
            }
            HapticCue.REJECT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
            HapticCue.FOCUS -> HapticFeedbackConstants.CLOCK_TICK
            HapticCue.LOCK -> HapticFeedbackConstants.LONG_PRESS
            HapticCue.GESTURE_START -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.GESTURE_START
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            HapticCue.GESTURE_END -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.GESTURE_END
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            HapticCue.SHUTTER -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.VIRTUAL_KEY
            }
        }
        target.performHapticFeedback(feedback)
        if (cue == HapticCue.SHUTTER) {
            target.postDelayed(
                { target.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) },
                42L
            )
        }
    }

    private fun selectLens(mode: LensMode) {
        if (recordingBlocks()) return
        if (maxPixelShot != null || !binding.shutterButton.isEnabled) {
            blockNotice("上一张还在处理，稍等一下"); return
        }
        if (ultraSelected && mode != LensMode.WIDE) {
            showMoonNotice(MoonI18n.tr(this, "200 MP 仅使用 1× 主摄，关闭后可切换镜头"), Toast.LENGTH_SHORT)
            return
        }
        if (mode == LensMode.ULTRA_WIDE && (!rearUltraWideAvailable || videoMode && videoAuxUltraFailed && rearAuxUltra != null)) {
            blockNotice("这台手机系统未向第三方开放超广角镜头，Moon 只能用主摄拍摄")
            return
        }
        if (mode == LensMode.DETAIL_ZOOM && !rearDetailZoomAvailable) return
        playHaptic(HapticCue.SELECT)
        pendingRearLens = mode
        // A vendor extension can restrict a real logical ultra-wide advertised by its stock Android route.
        val wasLogicalFallback = logicalUltraUsesStandard
        logicalUltraUsesStandard = !videoMode && mode == LensMode.ULTRA_WIDE &&
            (wasLogicalFallback || RearZoom.needsNativeUltraWhenExtensionLimits(
                standardRearMinZoomRatio, minZoomRatio, activeExtensionMode != ExtensionMode.NONE
            ))
        val requiresStandardPipeline = when {
            accessoryFor(mode) != null -> true
            logicalUltraUsesStandard -> true
            activeAccessory != null || wasLogicalFallback -> false
            else -> forceStandardCamera
        }
        if (usingFrontCamera || forceStandardCamera != requiresStandardPipeline || activeAccessory != accessoryFor(mode)) {
            usingFrontCamera = false
            forceStandardCamera = requiresStandardPipeline
            flashMode = ImageCapture.FLASH_MODE_OFF
            updateFlashButton()
            bindCamera()
            return
        }
        applyRearLens(camera ?: return, mode)
    }

    private fun applyRearLens(activeCamera: Camera, mode: LensMode) {
        val intrinsic = activeAccessory?.intrinsic ?: 1f
        val zoom = when (mode) {
            LensMode.ULTRA_WIDE -> if (rearUltraWideAvailable)
                RearZoom.cameraRatio(ultraShortcut, intrinsic, minZoomRatio, maxZoomRatio) else null
            LensMode.WIDE -> RearZoom.WIDE.coerceIn(minZoomRatio, maxZoomRatio)
            LensMode.DETAIL_ZOOM -> if (rearDetailZoomAvailable)
                RearZoom.cameraRatio(deviceTuning.zoomShortcut, intrinsic, minZoomRatio, maxZoomRatio)
                    ?: activeAccessory?.let {
                        val minimum = minZoomRatio * it.intrinsic
                        if (deviceTuning.isNearbyLens(minimum)) minZoomRatio else null
                    } else null
            LensMode.CUSTOM -> return
        } ?: run {
            blockNotice("当前镜头不支持这个焦段")
            return
        }
        lensMode = mode
        val request = activeCamera.cameraControl.setZoomRatio(zoom)
        request.addListener({
            if (camera === activeCamera && runCatching { request.get() }.isFailure) {
                MoonCaptureTrace.log(this, "lens-zoom-failed",
                    "mode=" + mode + " zoom=" + zoom + " streamReady=" + cameraStreamReady)
                blockNotice("变焦没成功，仍是当前焦段")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleCameraFacing() {
        if (recordingBlocks()) return
        if (maxPixelShot != null || !binding.shutterButton.isEnabled) {
            blockNotice("上一张还在处理，稍等一下"); return
        }
        if (ultraSelected) {
            showMoonNotice(MoonI18n.tr(this, "200 MP 仅使用后置 1×，关闭后可切换前摄"), Toast.LENGTH_SHORT)
            return
        }
        playHaptic(HapticCue.SELECT)
        usingFrontCamera = !usingFrontCamera
        forceStandardCamera = false
        pendingRearLens = LensMode.WIDE
        lensMode = if (usingFrontCamera) LensMode.CUSTOM else LensMode.WIDE
        flashMode = ImageCapture.FLASH_MODE_OFF
        updateFlashButton()
        if (usingFrontCamera) updateFrontCameraSelection()
        else updateLensSelection(1f)
        bindCamera()
    }

    private fun updateFrontCameraSelection() {
        setLensSelected(binding.lensUltraWideButton, false)
        setLensSelected(binding.lensWideButton, false)
        setLensSelected(binding.lensCropButton, false)
        binding.frontCameraButton.setBackgroundColor(Color.TRANSPARENT)
        binding.frontCameraButton.imageTintList = ColorStateList.valueOf(getColor(R.color.chrome_fg))
        binding.frontCameraButton.alpha = 1f
        binding.frontCameraButton.contentDescription = MoonI18n.tr(this, "切换后置相机")
    }

    private fun updateLensSelection(zoom: Float) {
        val effective = zoom * (activeAccessory?.intrinsic ?: 1f)
        val mode = when {
            rearUltraWideAvailable && abs(effective - ultraShortcut) < 0.08f -> LensMode.ULTRA_WIDE
            abs(effective - RearZoom.WIDE) < 0.08f -> LensMode.WIDE
            abs(effective - deviceTuning.zoomShortcut) < 0.12f ||
                activeAccessory == rearAuxDetail && activeAccessory != null && deviceTuning.isNearbyLens(effective) -> LensMode.DETAIL_ZOOM
            else -> LensMode.CUSTOM
        }
        lensMode = mode
        setLensSelected(binding.lensUltraWideButton, mode == LensMode.ULTRA_WIDE)
        setLensSelected(binding.lensWideButton, mode == LensMode.WIDE)
        setLensSelected(binding.lensCropButton, mode == LensMode.DETAIL_ZOOM)
        binding.frontCameraButton.setBackgroundColor(Color.TRANSPARENT)
        binding.frontCameraButton.imageTintList = ColorStateList.valueOf(getColor(R.color.chrome_fg))
        binding.frontCameraButton.alpha = 0.72f
        binding.frontCameraButton.contentDescription = MoonI18n.tr(this, "切换前置相机")
        binding.lensUltraWideButton.isEnabled = true
        binding.lensUltraWideButton.alpha = if (rearUltraWideAvailable) 1f else 0.35f
        binding.lensCropButton.isEnabled = rearDetailZoomAvailable
        binding.lensCropButton.alpha = if (rearDetailZoomAvailable) 1f else 0f
    }

    @ExperimentalCamera2Interop
    private fun focusAt(x: Float, y: Float, locked: Boolean) {
        val activeCamera = camera ?: return
        playHaptic(if (locked) HapticCue.LOCK else HapticCue.FOCUS)
        if (!locked) setAeLock(false)
        val pointFactory = binding.previewView.meteringPointFactory
        val focusPoint = pointFactory.createPoint(x, y, FOCUS_METERING_SIZE)
        val exposurePoint = pointFactory.createPoint(x, y, EXPOSURE_METERING_SIZE)
        val builder = FocusMeteringAction.Builder(focusPoint, FocusMeteringAction.FLAG_AF)
            .addPoint(exposurePoint, FocusMeteringAction.FLAG_AE)
        if (locked) builder.disableAutoCancel() else builder.setAutoCancelDuration(3, TimeUnit.SECONDS)
        val focusAttempt = ++focusEpoch
        val focusFuture = activeCamera.cameraControl.startFocusAndMetering(builder.build())
        // Focus/metering is fire-and-forget for the shutter, but a silent
        // HAL must not leave the focus ring/lock state hanging forever.
        binding.root.postDelayed({
            if (focusAttempt == focusEpoch && !focusFuture.isDone) {
                MoonCaptureTrace.log(this, "focus-timeout", "locked=" + locked)
                if (locked) { focusLocked = false; showFocusRing(x, y, false) }
            }
        }, 3_000L)
        focusLocked = locked
        binding.focusLockBadge.visibility = View.GONE
        showFocusRing(x, y, locked)
        if (locked) {
            focusFuture.addListener({
                if (camera !== activeCamera || !focusLocked || focusAttempt != focusEpoch) return@addListener
                val success = runCatching { focusFuture.get().isFocusSuccessful }.getOrDefault(false)
                if (success) {
                    binding.focusLockBadge.setText(R.string.camera_focus_locked)
                    binding.focusLockBadge.visibility = View.VISIBLE
                    val exposureLock = setAeLock(true)
                    exposureLock?.addListener({
                        if (camera === activeCamera && focusLocked && focusAttempt == focusEpoch &&
                            runCatching { exposureLock.get() }.isSuccess) {
                            binding.focusLockBadge.setText(R.string.camera_focus_ae_locked)
                        }
                    }, ContextCompat.getMainExecutor(this))
                } else {
                    focusLocked = false
                    showFocusRing(x, y, false)
                }
            }, ContextCompat.getMainExecutor(this))
        }
    }

    @ExperimentalCamera2Interop
    private fun setAeLock(locked: Boolean): com.google.common.util.concurrent.ListenableFuture<Void?>? {
        val active = camera ?: return null
        if (locked && runCatching {
                Camera2CameraInfo.from(active.cameraInfo)
                    .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)
            }.getOrNull() != true) return null
        val control = active.cameraControl
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
            .build()
        return runCatching {
            Camera2CameraControl.from(control).addCaptureRequestOptions(options)
        }.onFailure {
            Log.d(CAMERA_LOG_TAG, "AE lock not exposed by active OEM extension", it)
        }.getOrNull()
    }

    private fun clearFocusFeedback() {
        ++focusEpoch
        focusLocked = false
        binding.focusLockBadge.visibility = View.GONE
        binding.focusRing.animate().cancel()
        binding.focusRing.visibility = View.GONE
        binding.exposureGestureIndicator.animate().cancel()
        binding.exposureGestureIndicator.visibility = View.GONE
    }

    private fun showFocusRing(x: Float, y: Float, locked: Boolean) {
        binding.focusRing.apply {
            animate().cancel()
            visibility = View.VISIBLE
            alpha = 1f
            scaleX = 1.3f
            scaleY = 1.3f
            this.x = binding.viewfinderContainer.x + binding.previewView.x + x - width / 2f
            this.y = binding.viewfinderContainer.y + binding.previewView.y + y - height / 2f
            animate().scaleX(1f).scaleY(1f).setStartDelay(0L).setDuration(180).withEndAction {
                if (!locked) {
                    animate().alpha(0f).setStartDelay(850).setDuration(300)
                        .withEndAction { visibility = View.GONE }.start()
                }
            }.start()
        }
    }

    private fun motionEnabled() = android.animation.ValueAnimator.areAnimatorsEnabled()

    private fun settleModeStrip() {
        binding.lookSelector.setMode(cameraMode(), animate = motionEnabled())
    }

    private var timelineMedia: String? = null
    private var albumPlayer: android.widget.VideoView? = null
    private data class VideoTile(val uri: Uri, val name: String, val ms: Long)
    private fun setTimelineMedia(mode: String?) {
        exitAlbumSelecting(refresh = false)
        if (mode != "device") deviceGalleryExitSelection = null
        if (mode != null) pendingSavedCopyFocus = null
        if (mode != "device") {
            deviceGalleryAnchor = null
            deviceGalleryAccessOnLoad = null
            devicePhotoNavigation = emptyList()
        }
        albumPlayer?.stopPlayback(); albumPlayer = null
        timelineMedia = mode
        if (mode != null && rollSelecting) finishBurstReview() else refreshSelectionControls()
        binding.timelineAlternate.removeAllViews()
        binding.timelineAlternate.visibility = if (mode == null) View.GONE else View.VISIBLE
        binding.timelineScroll.visibility = if (mode == null) View.VISIBLE else View.INVISIBLE
        timelineRecycler.activateImages(mode == null && binding.rollTimelineOverlay.visibility == View.VISIBLE && isAppResumed)
        binding.timelineTitle.text = MoonI18n.tr(this, when (mode) { "device" -> "本机相册"; "video", "player" -> "录像"; else -> "Moon" })
        binding.timelineImportButton.text = MoonI18n.tr(this, if (mode == "device") "选片" else "本机")
        binding.timelineCategories.visibility = if (mode == "device") View.GONE else View.VISIBLE
        binding.timelineImportButton.contentDescription = MoonI18n.tr(this, if (mode == "device") "使用系统选片" else "浏览本机相册")
        binding.timelineCloseButton.contentDescription = when (mode) {
            "player" -> "返回录像"
            "device", "video" -> "返回 Moon 相册"
            else -> "关闭相册"
        }
        if (mode != null) binding.stickyMonthHeader.visibility = View.INVISIBLE
    }

    private fun showVideoRoll() {
        setTimelineMedia("video")
        renderTimelineFilterChips()
        val host = binding.timelineAlternate
        val status = TextView(this).apply { gravity = Gravity.CENTER; text = MoonI18n.tr(this, "正在读取录像…") }
        host.addView(status,FrameLayout.LayoutParams(-1,-1))
        galleryExecutor.execute {
            val rows = mutableListOf<VideoTile>()
            runCatching {
                val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val cols = arrayOf(MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.DURATION)
                val query = "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
                contentResolver.query(collection,cols,query,arrayOf("DCIM/Moon-Cam-Test/Video/"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use {
                    while (rows.size < 150 && it.moveToNext()) rows += VideoTile(
                        android.content.ContentUris.withAppendedId(collection,it.getLong(0)),it.getString(1),it.getLong(2))
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing || timelineMedia != "video" || status.parent !== host) return@runOnUiThread
                videoRows = rows
                if (rows.isEmpty()) { status.text = MoonI18n.tr(this, "还没有录像"); return@runOnUiThread }
                host.removeAllViews()
                val grid = android.widget.GridView(this).apply {
                    numColumns = 3; horizontalSpacing = dp(2f).toInt(); verticalSpacing = dp(2f).toInt()
                }
                grid.adapter = object : android.widget.BaseAdapter() {
                    override fun getCount() = rows.size
                    override fun getItem(index: Int) = rows[index]
                    override fun getItemId(index: Int) = rows[index].uri.lastPathSegment?.toLongOrNull() ?: index.toLong()
                    override fun getView(index: Int,recycled: View?,parent: ViewGroup): View {
                        val current = rows[index]
                        val n = (parent.width/3).coerceAtLeast(dp(72f).toInt())
                        val frame = (recycled as? FrameLayout) ?: FrameLayout(this@MainActivity).apply {
                            background = android.graphics.drawable.ColorDrawable(getColor(R.color.surface_container_high))
                            val thumb = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                            addView(thumb,FrameLayout.LayoutParams(-1,-1))
                            val stamp = TextView(context).apply {
                                gravity = Gravity.CENTER; textSize = 11.5f; setTextColor(Color.WHITE)
                                setPadding(dp(7f).toInt(),0,dp(7f).toInt(),0)
                                setBackgroundResource(R.drawable.photo_type_badge)
                            }
                            addView(stamp,FrameLayout.LayoutParams(-2,dp(24f).toInt(),Gravity.BOTTOM or Gravity.END))
                            val check = TextView(context).apply {
                                gravity = Gravity.CENTER; textSize = 13f; visibility = View.GONE
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }
                            addView(check,FrameLayout.LayoutParams(dp(26f).toInt(),dp(26f).toInt(),
                                Gravity.TOP or Gravity.END).apply {
                                topMargin = dp(4f).toInt(); marginEnd = dp(4f).toInt()
                            })
                        }
                        frame.layoutParams = android.widget.AbsListView.LayoutParams(-1,n)
                        val thumb = frame.getChildAt(0) as ImageView
                        val stamp = frame.getChildAt(1) as TextView
                        val check = frame.getChildAt(2) as TextView
                        val picked = videoSelecting && current.uri in videoSelectedUris
                        check.visibility = if (videoSelecting) View.VISIBLE else View.GONE
                        check.text = if (picked) "✓" else "○"
                        check.setTextColor(if (picked) Color.BLACK else Color.WHITE)
                        check.background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.OVAL
                            setColor(if (picked) Color.WHITE else 0x66000000)
                            setStroke(dp(1f).toInt(), if (picked) Color.WHITE else 0xB3FFFFFF.toInt())
                        }
                        thumb.alpha = if (picked) 0.55f else 1f
                        frame.foreground = if (picked)
                            android.graphics.drawable.GradientDrawable().apply {
                                setColor(Color.TRANSPARENT); setStroke(dp(3f).toInt(), Color.WHITE)
                            } else null
                        val total = current.ms.coerceAtLeast(0)/1000
                        stamp.text = String.format(Locale.US,"%d:%02d",total/60,total%60)
                        frame.contentDescription = MoonI18n.tr(frame.context, "播放录像 ${index+1}，时长 ${stamp.text}")
                        thumb.tag = current.uri
                        thumb.setImageDrawable(null)
                        galleryExecutor.execute {
                            val cover = if (Build.VERSION.SDK_INT >= 29) runCatching { contentResolver.loadThumbnail(current.uri,android.util.Size(240,240),null) }.getOrNull() else null
                            runOnUiThread {
                                if (thumb.tag == current.uri && timelineMedia == "video") thumb.setImageBitmap(cover)
                                else cover?.recycle()
                            }
                        }
                        return frame
                    }
                }
                videoGridAdapter = grid.adapter as? android.widget.BaseAdapter
                grid.setOnItemClickListener { _,_,index,_ ->
                    val tile = rows.getOrNull(index) ?: return@setOnItemClickListener
                    if (videoSelecting) {
                        playHaptic(HapticCue.SELECT)
                        if (!videoSelectedUris.remove(tile.uri)) videoSelectedUris.add(tile.uri)
                        videoGridAdapter?.notifyDataSetChanged()
                        refreshAlbumSelectBar()
                    } else showAlbumVideo(tile)
                }
                grid.setOnItemLongClickListener { _,_,index,_ ->
                    val tile = rows.getOrNull(index) ?: return@setOnItemLongClickListener false
                    playHaptic(HapticCue.CONFIRM)
                    if (!videoSelecting) { videoSelecting = true; videoSelectedUris.clear() }
                    if (!videoSelectedUris.remove(tile.uri)) videoSelectedUris.add(tile.uri)
                    videoGridAdapter?.notifyDataSetChanged()
                    refreshAlbumSelectBar()
                    true
                }
                host.addView(grid,FrameLayout.LayoutParams(-1,-1))
            }
        }
    }

    private fun showAlbumVideo(tile: VideoTile) {
        setTimelineMedia("player")
        val host = binding.timelineAlternate
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val video = android.widget.VideoView(this)
        albumPlayer = video
        column.addView(video,LinearLayout.LayoutParams(-1,0,1f))
        val toolbar = LinearLayout(this)
        fun action(name:String, icon:String, click: () -> Unit) {
            toolbar.addView(TextView(this).apply {
                text = name; textSize = 11.5f; gravity = Gravity.CENTER; isFocusable = true
                val art = MoonLineIcon(icon,getColor(R.color.chrome_fg))
                val n = dp(21f).toInt(); art.setBounds(0,0,n,n)
                setCompoundDrawables(null,art,null,null)
                setOnClickListener { click() }
            },LinearLayout.LayoutParams(0,dp(54f).toInt(),1f))
        }
        action(MoonI18n.tr(this, "返回录像"),"back",::showVideoRoll)
        action(MoonI18n.tr(this, "分享"),"share") {
            val intent = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM,tile.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(Intent.createChooser(intent,"分享录像")) }
                .onFailure { showError(MoonI18n.tr(this, "无法分享"),"录像仍保存在相册。") }
        }
        action(MoonI18n.tr(this, "删除"),"trash") {
            AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "删除当前录像？")).setMessage(MoonI18n.tr(this, "只删除这段录像。"))
                .setNegativeButton(MoonI18n.tr(this, "取消"),null).setPositiveButton(MoonI18n.tr(this, "删除")) { _,_ ->
                    val wasPlaying = video.isPlaying
                    if (wasPlaying) video.pause()
                    galleryExecutor.execute {
                        val removed = runCatching { contentResolver.delete(tile.uri,null,null)>0 }.getOrDefault(false)
                        runOnUiThread {
                            if (!isDestroyed && albumPlayer === video) {
                                if (removed) showVideoRoll() else {
                                    if (wasPlaying) video.start()
                                    showError(MoonI18n.tr(this, "无法删除"),"录像仍保存在相册。")
                                }
                            }
                        }
                    }
                }.showMoonConfirmation(this, destructive = true, forceModern = settingsOpen)
        }
        column.addView(toolbar,LinearLayout.LayoutParams(-1,-2))
        host.addView(column,FrameLayout.LayoutParams(-1,-1))
        val controls = android.widget.MediaController(this).apply { setAnchorView(video) }
        video.setVideoURI(tile.uri)
        video.setMediaController(controls)
        video.setOnPreparedListener { if (albumPlayer === video) video.start() }
        video.setOnErrorListener { _,_,_ ->
            if (albumPlayer === video) showError(MoonI18n.tr(this, "无法播放"),"文件可能还没保存完整。")
            true
        }
    }

    private fun openCameraHandle() {
        if (normalPhotoMode() && !directorEnabled()) setDirectorFromCamera(true) else setDrawer(true)
    }

    private fun setDirectorFromCamera(enable: Boolean) {
        if (!normalPhotoMode() || !isCameraViewVisible() || recording != null || shutterGate.busy) return
        val changed = directorEnabled() != enable
        if (changed) framePrefs.edit().putBoolean("moon_director_enabled", enable)
            .putBoolean("moon_director_show_guide", true).remove("moon_director_template").apply()
        if (!enable) {
            setDrawer(false)
            resetDirectorAnalysis()
        }
        if (floatingDirectorZoom != usesFloatingDirectorZoom()) applyAdaptiveFoldLayout()
        if (changed) resumeCameraSession(rebind = true)
        if (enable) setDrawer(true)
        updateFilterExpandCue()
        syncDirectorOverlay()
        syncDirectorSwitch()
    }

    /** 取景页右下角导演开关：与 directorEnabled() 单一数据源双向同步。 */
    private fun syncDirectorSwitch() {
        val bar = binding.directorSwitchBar
        bar.visibility = if (normalPhotoMode() && !drawerOpen &&
            binding.rollTimelineOverlay.visibility != View.VISIBLE &&
            binding.resultOverlay.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        binding.directorSwitch.setChecked(directorEnabled(), animate = false)
        binding.directorSwitch.contentDescription = MoonI18n.tr(this,
            if (directorEnabled()) "构图导演已开启，拨关关闭" else "构图导演已关闭，拨开开启并打开设置")
    }

    private fun configureDirectorSwitch() {
        binding.directorSwitch.onToggle = { checked ->
            playHaptic(HapticCue.SELECT)
            if (checked) {
                setDirectorFromCamera(true)
                if (directorEnabled()) directorSettings() else syncDirectorSwitch()
            } else {
                setDirectorFromCamera(false)
                syncDirectorSwitch()
            }
        }
        syncDirectorSwitch()
    }

    private fun canPreviewDirectorDrawerDrag() = !drawerOpen && directorInPhoto() &&
        !directCapture && recording == null && isCameraViewVisible() && motionEnabled()

    private fun previewDirectorDrawerDrag(up: Float) {
        if (!canPreviewDirectorDrawerDrag()) return
        val tray = binding.cameraDrawer
        if (!directorDrawerDragPreview) {
            tray.animate().cancel()
            renderCameraDrawer()
            directorDrawerDragPreview = true
            tray.visibility = View.VISIBLE
        }
        // Finger only affects the lightweight tray properties. No preview sampling or blur.
        val travel = dp(154f)
        val progress = (up / travel).coerceIn(0f, 1f)
        tray.translationY = travel * (1f - progress)
        tray.alpha = .34f + .66f * progress
    }

    private fun cancelDirectorDrawerDrag() {
        if (!directorDrawerDragPreview) return
        directorDrawerDragPreview = false
        val tray = binding.cameraDrawer
        fun clear() {
            if (drawerOpen || directorDrawerDragPreview) return
            tray.visibility = View.GONE
            tray.alpha = 1f
            tray.translationY = 0f
            tray.removeAllViews()
            updateFilterExpandCue()
        }
        if (motionEnabled()) {
            tray.animate().translationY(dp(154f)).alpha(0f).setDuration(105L)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { clear() }.start()
        } else clear()
    }

    private fun setDrawer(open: Boolean) {
        val drawer = binding.cameraDrawer
        if (open == drawerOpen || open && (recording != null || !isCameraViewVisible())) {
            if (!drawerOpen) cancelDirectorDrawerDrag()
            return
        }
        if (open) cancelCameraCountdown() // 打开抽屉与构图面板/设置/模式切换一致，先取消倒计时。
        val followedFinger = open && directorDrawerDragPreview && directorInPhoto() && !directCapture
        if (directorDrawerDragPreview && !followedFinger) cancelDirectorDrawerDrag()
        directorDrawerDragPreview = false
        val opticalDirector = directorInPhoto() && !directorLocalFilters && !directCapture
        if (open && directCapture) {
            drawerOpen = true
            updateFilterExpandCue()
            // 界面先行：抽屉状态先响应，内容下一帧填，避免点击停顿。
            binding.root.post { if (drawerOpen && directCapture) openCaptureArchive() }
            return
        }
        drawerOpen = open
        if (!open) directorLocalFilters = false
        updateFilterExpandCue()
        syncDirectorOverlay()
        if (!open) refreshVideoDrawerSelection = null
        if (!open && captureRecipeSheet != null) {
            val sheet = captureRecipeSheet
            captureRecipeSheet = null
            sheet?.dismiss()
        }
        drawer.animate().cancel()
        fun dismissLocalDrawer() {
            if (drawerOpen) return
            drawer.visibility = View.GONE
            drawer.alpha = 1f
            drawer.translationY = 0f
            drawer.removeAllViews()
            updateFilterExpandCue()
        }
        if (open) {
            drawer.visibility = View.VISIBLE
            // 先动画后填内容：渲染延后一帧，点击/上滑立即动起来。
            if (!followedFinger) drawer.post { if (drawerOpen) renderCameraDrawer() }
            if (motionEnabled()) {
                if (!followedFinger) {
                    drawer.alpha = if (opticalDirector) .82f else .78f
                    drawer.translationY = dp(if (opticalDirector) 20f else 8f)
                }
                drawer.animate().translationY(0f).alpha(1f)
                    .setDuration(if (opticalDirector) 180L else 130L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.55f)).start()
            } else {
                drawer.alpha = 1f
                drawer.translationY = 0f
            }
        } else if (drawer.visibility == View.VISIBLE && motionEnabled()) {
            drawer.animate().translationY(dp(if (opticalDirector) 14f else 6f)).alpha(0f)
                .setDuration(if (opticalDirector) 125L else 100L)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { dismissLocalDrawer() }.start()
        } else {
            dismissLocalDrawer()
        }
    }

    private fun updateDirectorZoomChrome() {
        fun pill(edge: Boolean) = android.graphics.drawable.InsetDrawable(
            android.graphics.drawable.GradientDrawable().apply {
                setColor(0xB31A1C21.toInt())
                cornerRadius = dp(20f)
                if (edge) setStroke(zoomLayoutPx(1), 0x44FFFFFF)
            }, 0, zoomLayoutPx(8), 0, zoomLayoutPx(8)
        )
        binding.lensSelector.background = if (floatingDirectorZoom) pill(false) else null
        binding.filterHandle.apply {
            background = if (floatingDirectorZoom) pill(true) else null
            minimumWidth = zoomLayoutPx(48)
            val inset = zoomLayoutPx(5)
            setPaddingRelative(inset, 0, inset, 0)
        }
        updateFilterExpandCue()
    }

    private fun updateFilterExpandCue() {
        syncDirectorSwitch()
        val coversZoom = floatingDirectorZoom && (drawerOpen || binding.cameraDrawer.visibility == View.VISIBLE)
        binding.lensSelector.visibility = if (coversZoom) View.INVISIBLE else View.VISIBLE
        if (coversZoom && binding.zoomGestureHUD.visibility == View.VISIBLE) {
            binding.zoomGestureHUD.removeCallbacks(hideZoomGesture)
            binding.zoomGestureHUD.animate().cancel()
            binding.zoomGestureHUD.visibility = View.GONE
        }
        binding.filterHandle.apply {
            // The open surfaces have their own downward cue, over the same region.
            visibility = if (recording == null && !drawerOpen && !coversZoom) View.VISIBLE else View.GONE
            // 取景区只留箭头图标，说明文字进无障碍描述。
            text = ""
            compoundDrawablePadding = 0
            contentDescription = MoonI18n.tr(this, when {
                directCapture -> "打开 AI 冲洗方案"
                directorInPhoto() -> "打开构图与滤镜"
                normalPhotoMode() -> getString(R.string.moon_director_open_off)
                else -> "打开本地滤镜"
            })
        }
    }

    private fun openCaptureArchive() {
        // 扣点/余额从拍摄页挪到这里说清；点数不足可直达购买。
        var statusAction: (() -> Unit)? = null
        val statusLine = when {
            MoonCloud.enabled(this) && MoonCloud.cachedPoints(this) == null && !MoonAccount.isLoggedIn(this) -> {
                statusAction = {
                    captureRecipeSheet?.dismiss(); captureRecipeSheet = null; drawerOpen = false
                    showSettings(firstRun = false)
                    settingsUi.show(MoonSettingsPanel.Page.CLOUD)
                }
                getString(R.string.moon_drawer_status_login)
            }
            MoonCloud.enabled(this) -> {
                val points = MoonCloud.pointsFor(this)
                val balance = MoonCloud.cachedPoints(this)
                if (balance != null && balance < points) {
                    statusAction = {
                        captureRecipeSheet?.dismiss(); captureRecipeSheet = null; drawerOpen = false
                        showSettings(firstRun = false)
                        settingsUi.show(MoonSettingsPanel.Page.CLOUD)
                    }
                    if (BuildConfig.PLAY_BUILD) getString(R.string.moon_drawer_status_points_low, points, balance)
                    else getString(R.string.moon_drawer_status_points_low_buy, points, balance)
                } else if (balance != null) getString(R.string.moon_drawer_status_points, points, balance)
                else getString(R.string.moon_drawer_status_points_only, points)
            }
            editingProvider() == null -> {
                statusAction = {
                    captureRecipeSheet?.dismiss(); captureRecipeSheet = null; drawerOpen = false
                    showSettings(firstRun = false)
                    settingsUi.show(MoonSettingsPanel.Page.DEVELOP)
                }
                getString(R.string.moon_drawer_status_unconfigured)
            }
            else -> getString(R.string.moon_drawer_status_own)
        }
        // 快捷抽屉（1.5.24 UI）：约 1/3 屏，当前/收藏/最近快速切换；
        // 完整库从「全部配方」进入。选中自动收起回取景。
        fun openFullLibrary() {
            captureRecipeSheet = showPresetLibrary(gradePresets, recipeCopy("AI 冲洗"), gradePresets.selectedOrNull()?.id ?: "", onSelect = { preset ->
                if (gradePresets.select(preset.id)) refreshGradeLabels()
                updateRetroControls()
            }, onExtra = { gradeDialogs.quickInput(gradePresets.selectedOrNull()?.id ?: "") { refreshGradeLabels() } },
                bindActualPreview = ::bindRecipePreview, captureSheet = true, onClosed = {
                drawerOpen = false
                updateFilterExpandCue()
                captureRecipeSheet = null
            }, statusLine = statusLine, onStatusAction = statusAction)
        }
        val all = runCatching { gradePresets.all() }.getOrDefault(emptyList())
        val byId = all.associateBy { it.id }
        // 无默认就明说未选（QA UI-05），不拿第一条冒充当前配方。
        val current = gradePresets.selectedOrNull()
        // 常用提示词优先（Otto 2026-12-26）：收藏 + 导入（自定义）在前，
        // 其次最近使用；当前配方不在其中时置顶保留选中态可见。
        val favoriteIds = gradePresets.favoriteIds()
        val importedIds = all.filter { it.custom }.map { it.id }
        val hasUsual = favoriteIds.isNotEmpty() || importedIds.isNotEmpty()
        val quickIds = (favoriteIds + importedIds + gradePresets.recentIds()).distinct()
        val quick = (listOfNotNull(current?.id) + quickIds).distinct()
            .mapNotNull { byId[it] }.take(12)
            .ifEmpty { all.filterNot { it.custom }.take(8) }
        val ink = getColor(R.color.chrome_fg)
        val muted = getColor(R.color.muted_white)
        fun px(n: Int) = dp(n.toFloat()).toInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(10), px(16), px(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(getColor(R.color.chrome_bg)); cornerRadius = px(20).toFloat()
            }
        }
        body.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(muted); cornerRadius = px(2).toFloat()
            }
        }, LinearLayout.LayoutParams(px(40), px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(10) })
        body.addView(TextView(this).apply {
            // 标题不重复卡片里的方案名（QA UI-13）；未选时明说。
            text = if (current != null) recipeCopy("当前配方")
                else recipeCopy("未选默认方案 · 点一张设为当前")
            textSize = 15f; setTextColor(ink)
            setTypeface(null, Typeface.BOLD); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        body.addView(TextView(this).apply {
            text = statusLine; textSize = 12f; setTextColor(muted); setPadding(0, px(4), 0, px(8))
            if (statusAction != null) setOnClickListener { statusAction?.invoke() }
        })
        if (!hasUsual) body.addView(TextView(this).apply {
            text = recipeCopy("收藏或导入的提示词会优先显示在这里 · 点星标或长按可收藏")
            textSize = 11.5f; setTextColor(muted); setPadding(0, 0, 0, px(8))
        })
        // 单格/双格开关（1.5.25）：仅当前配方支持双格切分时显示，与完整库共用全局模式。
        MoonDiptych.load(this)
        if (current != null && MoonDiptych.isDiptychEntry(null, current.recipe.direction) &&
            MoonDiptych.supports(current.recipe.direction)) {
            val dipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("双格" to MoonDiptych.Mode.BOTH, "单格" to MoonDiptych.Mode.SINGLE).forEach { (label, mode) ->
                dipRow.addView(TextView(this).apply {
                    text = recipeCopy(label); textSize = 13f; gravity = Gravity.CENTER; minHeight = px(40)
                    val sel = MoonDiptych.mode == mode
                    // 选中态反色，不用纯白块（日间黑底浅字/夜间浅底黑字）。
                    val day = MoonAppearance.isDay(this@MainActivity)
                    setTextColor(if (sel) (if (day) 0xffe6e6e6.toInt() else Color.BLACK) else ink)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (sel) (if (day) 0xff171717.toInt() else 0xffe6e6e6.toInt())
                            else getColor(R.color.chrome_recess))
                        cornerRadius = px(12).toFloat()
                    }
                    contentDescription = recipeCopy("呈现方式") + " " + recipeCopy(label) +
                        if (sel) "，" + recipeCopy("已选中") else ""
                    setOnClickListener {
                        MoonDiptych.save(this@MainActivity, mode)
                        showMoonNotice(recipeCopy("呈现方式") + " · " + recipeCopy(label), Toast.LENGTH_SHORT)
                        captureRecipeSheet?.dismiss(); openCaptureArchive()
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8) })
            }
            body.addView(dipRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        }
        val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(row); body.addView(scroll)
        quick.forEach { preset ->
            val selected = preset.id == current?.id
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(px(8), px(8), px(8), px(8))
                background = android.graphics.drawable.GradientDrawable().apply {
                    val day = MoonAppearance.isDay(this@MainActivity)
                    setColor(if (selected) (if (day) 0xff171717.toInt() else 0xffe6e6e6.toInt())
                        else getColor(R.color.chrome_recess))
                    cornerRadius = px(14).toFloat()
                }
                contentDescription = recipeTitle(preset, gradePresets.archive) +
                    if (selected) "，" + recipeCopy("当前配方") else ""
                setOnClickListener {
                    if (gradePresets.select(preset.id)) refreshGradeLabels()
                    updateRetroControls()
                    captureRecipeSheet?.dismiss()
                }
            }
            val cover = android.widget.ImageView(this).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(getColor(R.color.chrome_recess)); cornerRadius = px(10).toFloat()
                }
            }
            bindRecipePreview(cover, preset)
            card.addView(cover, LinearLayout.LayoutParams(px(64), px(64)))
            card.addView(TextView(this).apply {
                text = recipeTitle(preset, gradePresets.archive); textSize = 11f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER
                val day = MoonAppearance.isDay(this@MainActivity)
                setTextColor(if (selected) (if (day) 0xffe6e6e6.toInt() else Color.BLACK) else ink)
            }, LinearLayout.LayoutParams(px(76), -2).apply { topMargin = px(6) })
            row.addView(card, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) })
        }
        body.addView(TextView(this).apply {
            text = recipeCopy("全部配方 › · 上滑展开，下滑收起"); textSize = 14f; gravity = Gravity.CENTER; setTextColor(ink)
            setTypeface(null, Typeface.BOLD); minHeight = px(48)
            setOnClickListener { captureRecipeSheet?.dismiss(); openFullLibrary() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        val dialog = AlertDialog.Builder(this).setView(body).create()
        dialog.setOnDismissListener {
            if (captureRecipeSheet === dialog) {
                captureRecipeSheet = null; drawerOpen = false; updateFilterExpandCue()
            }
        }
        // 抽屉手势（1.5.25）：顶部把手区上滑进完整库、下滑收起；横滑卡片区不受影响。
        val expandDrawer = { dialog.dismiss(); openFullLibrary() }
        val collapseDrawer = { dialog.dismiss() }
        for (i in 0 until minOf(3, body.childCount)) {
            body.getChildAt(i).installVerticalExpandCue(onExpand = expandDrawer, onCollapse = collapseDrawer)
        }
        captureRecipeSheet = dialog
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            // 高度随内容，不再钉死 1/3 屏留整块空面（QA UI-03）。
            setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun renderCameraDrawer() {
        val root = binding.cameraDrawer
        root.removeAllViews()
        refreshVideoDrawerSelection = null
        if (directorInPhoto() && !directorLocalFilters) {
            root.background = null
            root.setPadding(0,0,0,0)
            val recommended = if (framePrefs.getBoolean("moon_director_recommend",true))
                MoonDirectorTemplate.recommended(null).map { it.id }.toSet() else emptySet()
            val options = listOf(MoonDirectorPanel.Template("moon_director_clear","自由拍摄","清除模板","全部",
                recommended = true)) + MoonDirectorTemplate.builtIns.map {
                MoonDirectorPanel.Template(it.id, it.title, it.previewHint(usingFrontCamera), it.category, recommended = it.id in recommended,
                    guide = if (it.category.contains("人像")) MoonDirectorPanel.Guide.OUTLINE else MoonDirectorPanel.Guide.COMPOSITION)
            }
            val referenceOptions = localDirectorReferences.map {
                MoonDirectorPanel.Template(it.id, it.title, getString(R.string.moon_local_ref_description), "自定义", recommended = false)
            } + MoonDirectorPanel.Template("moon_director_import",getString(R.string.moon_local_ref_import_title),getString(R.string.moon_local_ref_local_only),"自定义",recommended = false)
            val previewPack = MoonDirectorPanel.Template(MoonDirectorLibraryIndex.PACK_PREVIEW,
                getString(R.string.moon_pack_preview_title), getString(R.string.moon_local_ref_local_only),
                "自定义", recommended = false)
            val packOptions = installedPackGuides.map {
                MoonDirectorPanel.Template(it.id, it.title, it.hint, "自定义", recommended = false, customGuide = it)
            }
            root.addView(MoonDirectorPanel(this, !MoonAppearance.isDay(this), options + referenceOptions + previewPack + packOptions,
                directorCurrent()?.id, { selected ->
                    if (selected == MoonDirectorLibraryIndex.PACK_PREVIEW) {
                        setDrawer(false)
                        if (!inspectingDirectorPack) {
                            inspectingDirectorPack = true
                            runCatching {
                                directorPackPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                            }.onFailure {
                                inspectingDirectorPack = false
                                showMoonNotice(getString(R.string.moon_pack_preview_failed), Toast.LENGTH_LONG)
                            }
                        }
                        return@MoonDirectorPanel
                    }
                    if (selected == "moon_director_import") {
                        setDrawer(false)
                        directorReferencePicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        return@MoonDirectorPanel
                    }
                    val edit = framePrefs.edit()
                    if (selected == "moon_director_clear") edit.remove("moon_director_template")
                    else if (MoonDirectorTemplate.find(selected) != null || localDirectorReferences.any { it.id == selected } ||
                        installedPackGuides.any { it.id == selected }) {
                        edit.putString("moon_director_template",selected).putBoolean("moon_director_show_guide",true)
                        MoonDirectorWaterfall.noteUsed(this, selected)
                    }
                    edit.apply()
                    // 面板不关：详情区随切换更新，用户看完怎么拍再收起。
                    syncDirectorOverlay()
                }, { setDrawer(false) }, {
                    directorLocalFilters = true
                    renderCameraDrawer()
                }, onDisable = { setDirectorFromCamera(false) }), LinearLayout.LayoutParams(-1,-2))
            return
        }
        val retro = retroPaletteOrNull()
        val ink = retro?.ink ?: getColor(R.color.chrome_fg)
        val surface = retro?.panel ?: getColor(R.color.chrome_bg)
        val accentInk = retro?.accent ?: if (MoonAppearance.isDay(this)) 0xff111111.toInt() else 0xffffffff.toInt()
        val inset = retro?.plateStart ?: if (MoonAppearance.isDay(this)) 0xffeeeef1.toInt() else 0xff2a2b2e.toInt()
        fun px(n: Int) = dp(n.toFloat()).toInt()
        fun shade(color: Int, radius: Int = 14) = android.graphics.drawable.GradientDrawable().apply {
            setColor(color); cornerRadius = px(radius).toFloat()
        }
        fun label(value: String, size: Float, color: Int = ink) = TextView(this).apply {
            text = MoonI18n.tr(this, value); textSize = size; gravity = Gravity.CENTER; setTextColor(color)
        }
        val prefs = getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE)
        val favoritesKey = "moon20_local_favorites"
        val favorites = prefs.getStringSet(favoritesKey, emptySet()).orEmpty()
        root.background = shade(surface, 21)
        root.setPadding(px(12), px(3), px(12), px(8))
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(MoonI18n.tr(this, "本地滤镜"), 16f).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, px(48), 1f))
        header.addView(label(MoonI18n.tr(this, "下滑收起"), 13f).apply {
            minWidth = px(95)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_chevron_down, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(ink)
            contentDescription = MoonI18n.tr(this, "收起滤镜")
            setOnClickListener { setDrawer(false) }
            installVerticalExpandCue(onExpand = {}, onCollapse = { setDrawer(false) })
        }, LinearLayout.LayoutParams(-2, px(48)))
        if (directorInPhoto()) header.addView(label(MoonI18n.tr(this, "构图"),14f).apply {
            minWidth = px(48)
            setOnClickListener { directorLocalFilters = false; renderCameraDrawer() }
        },1,LinearLayout.LayoutParams(-2,px(48)))
        header.installVerticalExpandCue(onExpand = {}, onCollapse = { setDrawer(false) })
        root.addView(header)
        val chips = LinearLayout(this)
        listOf("收藏", "胶片", "风景", "黑白").forEach { title ->
            chips.addView(label(title, 13f).apply {
                isSelected = localDrawerGroup == title
                if (isSelected) background = shade(inset)
                setOnClickListener { localDrawerGroup = title; localDrawerX = 0; renderCameraDrawer() }
            }, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(5) })
        }
        root.addView(chips, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(9) })
        val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this); scroll.addView(row)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val cards = mutableListOf<Triple<LocalFilmRecipe, LinearLayout, TextView>>()
        val videoStatus = label("", 12f, retro?.muted ?: getColor(R.color.muted_white)).also {
            if (videoMode) root.addView(it, LinearLayout.LayoutParams(-1, px(28)))
        }
        fun drawSelection() {
            val failed = videoMode && boundVideoFilterRoute?.let(videoFilterRecovery::canUseEffect) == false
            val active = if (videoMode) activeVideoFilm().takeIf {
                cameraStreamReady && !failed && videoEffect?.unavailable == false
            } else photoFilm()
            if (videoMode) {
                val text = when {
                    failed && activeVideoFilm() != null -> "当前规格：已回退原色"
                    !cameraStreamReady -> "正在切换录像预览…"
                    active != null -> "当前录像：${active.label}"
                    else -> "当前录像：原色"
                }
                if (videoStatus.text.toString() != text) videoStatus.text = text
            }
            cards.forEach { (film, card, title) ->
                val selected = film == active
                if (card.isSelected == selected) return@forEach
                card.isSelected = selected
                card.background = if (selected) shade(inset) else null
                title.text = film.label + if (selected) " ✓" else ""
                title.setTextColor(if (selected) accentInk else ink)
            }
        }
        fun select(film: LocalFilmRecipe?) {
            if (videoMode) {
                val effect = videoEffect
                if (!cameraStreamReady || recording != null || recordingStopping) return
                if (film != null && (effect?.unavailable == true ||
                        boundVideoFilterRoute?.let(videoFilterRecovery::canUseEffect) == false)) {
                    showMoonNotice(MoonI18n.tr(this, "当前录像组合不支持此滤镜"), Toast.LENGTH_SHORT)
                    return
                }
                val was = activeVideoFilm()
                if (was == film && (film == null) == (effect == null)) return
                rememberCameraFilm(video = true, film = film)
                updateFilmForCamera(was)
            } else {
                rememberCameraFilm(video = false, film = film)
                applyStillPreviewLook()
                refreshCameraSettingLabels()
                updateBudgetIndicator()
            }
            drawSelection()
        }
        val shown = LocalFilmRecipe.entries.filter {
            when (localDrawerGroup) {
                "收藏" -> it.name in favorites
                "黑白" -> it == LocalFilmRecipe.MONO
                "风景" -> it in setOf(LocalFilmRecipe.DAY_SCENE, LocalFilmRecipe.NIGHT_SCENE)
                else -> it in setOf(LocalFilmRecipe.CCD, LocalFilmRecipe.WARM, LocalFilmRecipe.DISPOSABLE, LocalFilmRecipe.INSTANT, LocalFilmRecipe.CINE8)
            }
        }
        if (shown.isEmpty()) row.addView(label(MoonI18n.tr(this, "暂无收藏 · 去分类长按滤镜收藏"), 13f).apply {
            setOnClickListener { localDrawerGroup = "胶片"; localDrawerX = 0; renderCameraDrawer() }
        }, LinearLayout.LayoutParams(-2, px(88)))
        shown.forEach { film ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(px(5), px(5), px(5), 0)
                contentDescription = MoonI18n.tr(this, film.label) + MoonI18n.tr(this, if (film.name in favorites) "，已收藏" else "，长按收藏")
                isFocusable = true
                setOnClickListener { select(film) }
                setOnLongClickListener {
                    val updated = favorites.toMutableSet()
                    val added = updated.add(film.name)
                    if (!added) updated.remove(film.name)
                    prefs.edit().putStringSet(favoritesKey, updated).apply()
                    showMoonNotice(if (added) "已收藏" else "已取消收藏", Toast.LENGTH_SHORT)
                    localDrawerX = scroll.scrollX; renderCameraDrawer(); true
                }
            }
            val image = makeLocalFilmTile(film).apply { background = shade(0xff303237.toInt(), 6); clipToOutline = true }
            card.addView(image, LinearLayout.LayoutParams(px(67), px(67)))
            val title = label(film.label, 12f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            card.addView(title, LinearLayout.LayoutParams(-1, px(31)))
            row.addView(card, LinearLayout.LayoutParams(px(88), -2).apply { marginEnd = px(9) })
            cards.add(Triple(film, card, title))
        }
        if (videoMode) refreshVideoDrawerSelection = ::drawSelection
        drawSelection()
        val footer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = shade(inset) }
        if (retroChrome) footer.addView(label(MoonI18n.tr(this, "默认"), 13f).apply {
            contentDescription = MoonI18n.tr(this, "恢复默认滤镜")
            setOnClickListener { select(retroBody.recipe(videoMode, null)) }
        }, LinearLayout.LayoutParams(px(48), px(48)))
        footer.addView(label(MoonI18n.tr(this, "原色"), 13f).apply { setOnClickListener { select(null) } }, LinearLayout.LayoutParams(px(58), px(48)))
        footer.addView(label(MoonI18n.tr(this, "强度"), 12f), LinearLayout.LayoutParams(px(42), px(48)))
        footer.addView(android.widget.SeekBar(this).apply {
            max = 100; progress = cameraFilmStrength(); contentDescription = MoonI18n.tr(this, "滤镜强度")
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: android.widget.SeekBar, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    captureFilmPreviewStrength = value
                    if (videoMode) videoEffect?.strength(value) else applyStillPreviewLook()
                }
                override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(bar: android.widget.SeekBar) {
                    rememberCameraFilmStrength(bar.progress)
                    captureFilmPreviewStrength = null
                }
            })
        }, LinearLayout.LayoutParams(0, px(48), 1f))
        root.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        scroll.post { scroll.scrollTo(localDrawerX, 0) }
    }

    private fun makeLocalFilmTile(film: LocalFilmRecipe) = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageResource(R.drawable.moon_film_sample_scenic)
        val tone = ColorMatrix().apply { setSaturation(film.saturation) }
        val c = film.contrast
        val offset = 128f * (1f - c)
        tone.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, offset + film.red, 0f, c, 0f, 0f, offset + film.green,
            0f, 0f, c, 0f, offset + film.blue, 0f, 0f, 0f, 1f, 0f)))
        colorFilter = android.graphics.ColorMatrixColorFilter(tone)
    }

    private fun cameraMode() = if (toolsMode) 2 else if (videoMode) -1 else if (directCapture) 1 else 0

    private fun canSlideCameraMode() = !drawerOpen && !shutterGate.busy &&
        recording == null && !recordingStopping && !cuePending && isCameraViewVisible()

    private fun setCameraMode(mode: Int) {
        if (mode in -1..2 && mode != cameraMode() && recordingBlocks()) { settleModeStrip(); return }
        if (mode !in -1..2 || shutterGate.busy || recording != null || recordingStopping || cuePending) { settleModeStrip(); return }
        val from = cameraMode()
        if (mode != from) {
            cancelCameraCountdown()
            val transition = MoonCameraModeTransition.resolve(from, mode, directorEnabled())
            val leavingUltra = ultraSelected && mode != 0
            setDrawer(false)
            if(leavingUltra) disable200()
            clearPendingRecordingStart()
            videoMode = mode == -1
            directCapture = mode == 1
            toolsMode = mode == 2
            if (!toolsMode) closeFillLight()
            syncToolsPanel()
            if (transition.clearDirectorBeforeRebind) resetDirectorAnalysis()
            syncZoomShortcuts()
            if (!videoMode) silentNextVideo = false
            framePrefs.edit().putInt(MoonLaunchMode.LAST_MODE, mode).apply()
            playHaptic(HapticCue.SELECT)
            renderCameraChrome()
            android.util.Log.i("MoonPerf", "mode switch $from->$mode rebind=${transition.rebind || leavingUltra}")
            if (transition.rebind || leavingUltra) resumeCameraSession(rebind = true)
        } else settleModeStrip()
    }

    private fun syncToolsPanel() {
        android.util.Log.i("MoonPerf", "tools sync mode=$toolsMode")
        if (toolsMode && fillLightView?.visibility != View.VISIBLE) {
            val panel = toolsPanel ?: MoonToolsPanel(this) { tool ->
                if (tool.id == "fill_light") openFillLight()
            }.also {
                it.elevation = dp(9f)
                binding.root.addView(it, android.widget.FrameLayout.LayoutParams(-1, -1))
                toolsPanel = it
            }
            panel.visibility = View.VISIBLE
        } else toolsPanel?.visibility = View.GONE
    }

    private fun openFillLight() {
        if (!usingFrontCamera) toggleCameraFacing()
        val view = fillLightView ?: MoonFillLightView(this,
            onShutter = { runCameraShutter() },
            onClose = { closeFillLight(); syncToolsPanel() },
            onBrightness = { setFillBrightness(it) },
        ).also {
            it.elevation = dp(40f)
            binding.root.addView(it, android.widget.FrameLayout.LayoutParams(-1, -1))
            fillLightView = it
        }
        view.visibility = View.VISIBLE
        toolsPanel?.visibility = View.GONE
        if (savedBrightness == -2f) savedBrightness = window.attributes.screenBrightness
        setFillBrightness(1f)
    }

    private fun setFillBrightness(value: Float) {
        val attrs = window.attributes
        attrs.screenBrightness = value.coerceIn(0.05f, 1f)
        window.attributes = attrs
    }

    private fun restoreFillBrightness() {
        if (savedBrightness == -2f) return
        val attrs = window.attributes
        attrs.screenBrightness = savedBrightness
        window.attributes = attrs
        savedBrightness = -2f
    }

    private fun closeFillLight() {
        fillLightView?.visibility = View.GONE
        restoreFillBrightness()
    }

    private fun setCameraStyle(retro: Boolean) {
        if (retro) return // 复古机身入口已隐藏，不再进入复古外观。
        if (recording != null || shutterGate.busy || cuePending) return
        if (retroChrome == retro) return
        val previousVideoFilm = activeVideoFilm()
        setDrawer(false)
        captureFilmPreviewStrength = null
        retroChrome = retro
        clearPendingRecordingStart()
        if (retro && ultraSelected) disable200()
        getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean("retro_chrome", retro).apply()
        settingsUi.cameraStyle(retro)
        applyAdaptiveFoldLayout()
        renderCameraChrome()
        updateFilmForCamera(previousVideoFilm)
        if (!videoMode && isCameraViewVisible()) resumeCameraSession(rebind = true)
        refreshCameraSettingLabels()
        refreshGradeLabels()
    }

    private var displayedShutter = 0
    private fun showModeShutter(drawableId: Int) {
        if (displayedShutter == drawableId) return
        val old = displayedShutter
        displayedShutter = drawableId
        if (old != 0 && binding.shutterButton.isLaidOut && motionEnabled()) {
            val before = getDrawable(old)?.mutate()
            val after = getDrawable(drawableId)?.mutate()
            if (before != null && after != null) {
                val morph = android.graphics.drawable.TransitionDrawable(arrayOf(before, after))
                morph.isCrossFadeEnabled = true
                binding.shutterButton.background = morph
                morph.startTransition(130)
                return
            }
        }
        binding.shutterButton.setBackgroundResource(drawableId)
    }

    private fun renderCameraChrome() {
        showModeShutter(when {
            videoMode -> if (recording != null) R.drawable.moon20_video_stop else R.drawable.moon20_video_rec
            retroChrome -> R.drawable.moon_retro_back_shutter
            directCapture -> R.drawable.moon108_shutter_ai
            else -> R.drawable.moon103_shutter
        })
        binding.lookSelector.setBackgroundColor(Color.TRANSPARENT)
        binding.lookSelector.contentDescription = MoonI18n.tr(this, "拍摄模式")
        if (floatingDirectorZoom != usesFloatingDirectorZoom()) applyAdaptiveFoldLayout()
        updateCameraLevel()
        binding.shutterFlip.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.quickLocalFilmButton.setBackgroundColor(Color.TRANSPARENT)
        binding.quickPresetButton.setBackgroundColor(Color.TRANSPARENT)
        binding.quickLocalFilmButton.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.quickPresetButton.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.settingsButton.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.settingsButton.setImageResource(R.drawable.ph_gear_six)
        binding.cameraPreviewOverlay.visibility = View.GONE
        binding.qualityButton.visibility = View.VISIBLE
        if (!videoMode) updateQualityButton()
        else if (videoCapture == null) binding.qualityButton.contentDescription = MoonI18n.tr(this, "录像规格")
        binding.gridButton.visibility = View.VISIBLE
        binding.settingsButton.contentDescription = getString(R.string.settings_description)
        binding.promptQuickButton.visibility = View.VISIBLE
        updateGridButton()
        updateFilterExpandCue()
        updateStillFraming()
        applyStillPreviewLook()
        binding.toolRow.setBackgroundColor(Color.TRANSPARENT)
        binding.frontCameraButton.visibility = View.GONE
        binding.shutterFlip.visibility = View.VISIBLE
        if (!retroChrome) {
            binding.toolCaptureDivider.visibility = View.GONE
            binding.captureModeDivider.visibility = View.GONE
        }
        binding.colorLookButton.setText(R.string.moon_camera_video)
        binding.blackAndWhiteLookButton.setText(R.string.moon_camera_photo)
        binding.portraitLookButton.setText(R.string.moon_camera_ai)
        binding.toolsLookButton.setText(R.string.moon_camera_tools)
        binding.colorLookButton.setOnClickListener { setCameraMode(-1) }
        binding.blackAndWhiteLookButton.setOnClickListener { setCameraMode(0) }
        binding.portraitLookButton.setOnClickListener { setCameraMode(1) }
        binding.toolsLookButton.setOnClickListener { setCameraMode(2) }
        syncToolsPanel()
        binding.lookSelector.setPalette(if (retroChrome) MoonRetroMaterial.palette(this) else null)
        binding.lookSelector.setMode(cameraMode(), animate = motionEnabled())
        binding.quickPresetButton.visibility = View.GONE
        binding.quickLocalFilmButton.visibility = View.GONE
        updateDirectSummary()
        binding.videoMic.visibility = if (videoMode && silentNextVideo) View.VISIBLE else View.GONE
        binding.videoMic.text = MoonI18n.tr(this, "本次静音")
        binding.videoTimer.visibility = if (videoMode && recording != null) View.VISIBLE else View.GONE
        if (usesCameraSounds() && !cameraSoundsDelegate.isInitialized()) { cameraSounds }
        binding.retroFaceHost.visibility = if (retroChrome) View.VISIBLE else View.GONE
        listOf(binding.toolRow,binding.captureRow,binding.lookSelector).forEach {
            it.visibility = View.VISIBLE
        }
        binding.toolCaptureDivider.visibility = View.GONE
        binding.captureModeDivider.visibility = View.GONE
        binding.frontCameraButton.visibility = View.GONE
        updateStillControlOrientation()
        updateRetroControls()
        applyCameraControlInk()
        binding.shutterButton.contentDescription = MoonI18n.tr(this, when {
            videoMode && recording != null -> "结束录像并保存"
            videoMode -> "开始本地录像"
            directCapture -> "拍摄并生成，先保存原片"
            toolsMode -> "小工具"
            else -> "拍照，只保存到本机"
        })
        updateDirectSummary()
    }

    private val recipeArtCache = object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }
    private val recipeArtFiles by lazy {
        runCatching { assets.list("recipe_art").orEmpty().toHashSet() }.getOrDefault(emptySet<String>())
    }
    private fun recipeReferenceArt(id: String): android.graphics.drawable.Drawable? {
        if (gradePresets.archive.find(id)?.hasCurrentBundledCover == false) return null
        val filename = "$id.webp"
        if (filename !in recipeArtFiles) return null
        val bitmap = recipeArtCache.get(id) ?: try {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            assets.open("recipe_art/$filename").use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
            assets.open("recipe_art/$filename").use {
                android.graphics.BitmapFactory.decodeStream(it, null,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } catch (t: Throwable) { null }?.also { recipeArtCache.put(id,it) } ?: return null
        return android.graphics.drawable.BitmapDrawable(resources, bitmap)
    }

    private fun updateDirectSummary() {
        val title = gradePresets.selectedOrNull()?.let { recipeTitle(it, gradePresets.archive) }
            ?: recipeCopy("未选默认方案")
        binding.quickPresetButton.contentDescription = recipeCopy("AI 冲洗") + "：" + title
        // 取景页常态不显示方案名（Otto 2026-12-22）：当前方案只在上滑
        // 提示词面板呈现（当前卡+单格开关）。无障碍描述保留在配方按钮上。
        binding.directRecipeTitle.apply {
            visibility = View.GONE
            text = ""
            contentDescription = null
        }
    }

    private var lastPreviewLookKey: String? = null
    private fun applyStillPreviewLook() {
        val film = photoFilm().takeIf { !videoMode && !directCapture && !ultraSelected }
        if (film == null) {
            lastPreviewLookKey = null
            if (!videoMode && retroChrome) applyPreviewLook(photoLook)
            else binding.previewView.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }
        val amount = (captureFilmPreviewStrength ?: cameraFilmStrength()).coerceIn(0, 100) / 100f
        val lookKey = "${film.name}|$amount"
        if (lookKey == lastPreviewLookKey) return
        lastPreviewLookKey = lookKey
        val tone = ColorMatrix().apply { setSaturation(1f + (film.saturation - 1f) * amount) }
        val c = 1f + (film.contrast - 1f) * amount
        val o = 128f * (1f - c)
        tone.postConcat(ColorMatrix(floatArrayOf(c,0f,0f,0f,o+film.red*amount, 0f,c,0f,0f,o+film.green*amount,
            0f,0f,c,0f,o+film.blue*amount, 0f,0f,0f,1f,0f)))
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(tone) }
        binding.previewView.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        binding.previewView.setLayerPaint(paint)
        binding.previewView.invalidate()
    }

    private val videoFilterRecovery = VideoFilterRecovery()
    private data class VideoSpec(val quality: androidx.camera.video.Quality, val fps: Int?, val stable: Boolean = false)
    private val videoQualities = linkedMapOf(androidx.camera.video.Quality.UHD to "2160p",
        androidx.camera.video.Quality.FHD to "1080p", androidx.camera.video.Quality.HD to "720p", androidx.camera.video.Quality.SD to "标准")
    private var selectedVideoSpec: VideoSpec? = null
    private var selectedVideoSpecKey: String? = null
    private var videoAuxUltraFailed = false
    private fun videoCapabilityKey(info: androidx.camera.core.CameraInfo) = runCatching {
        Camera2CameraInfo.from(info).cameraId
    }.getOrDefault(if (usingFrontCamera) "front" else "rear")
    private fun videoPreferenceKey(base: String) =
        if(retroChrome) "retro_${retroBody.name}_$base" else base

    private fun preferredVideoEntries(info: androidx.camera.core.CameraInfo): Triple<String?,Int,Boolean> {
        val base = videoCapabilityKey(info)
        val key = videoPreferenceKey(base)
        return Triple(
            framePrefs.getString("moon_video_quality_"+key,framePrefs.getString("moon_video_quality_"+base,null)),
            framePrefs.getInt("moon_video_fps_"+key,framePrefs.getInt("moon_video_fps_"+base,30)),
            framePrefs.getBoolean("moon_video_stable_"+key,framePrefs.getBoolean("moon_video_stable_"+base,false))
        )
    }

    private fun strictVideo(quality: androidx.camera.video.Quality): androidx.camera.video.VideoCapture<androidx.camera.video.Recorder> =
        androidx.camera.video.VideoCapture.withOutput(androidx.camera.video.Recorder.Builder()
            .setQualitySelector(androidx.camera.video.QualitySelector.from(quality)).build())
    private fun applyVideoSpec(builder: androidx.camera.core.SessionConfig.Builder, spec: VideoSpec) = builder.apply {
        spec.fps?.let { setFrameRateRange(android.util.Range(it,it)) }
        if (spec.stable) setRequiredFeatureGroup(androidx.camera.core.featuregroup.GroupableFeature.PREVIEW_STABILIZATION)
    }
    private data class VideoCapabilityCacheKey(
        val cameraId: String, val filtered: Boolean, val quality: androidx.camera.video.Quality
    )
    // Activity-scoped and keyed by physical route; never persist device capability guesses.
    private val videoCapabilityCache = object : LinkedHashMap<VideoCapabilityCacheKey, List<VideoSpec>>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<VideoCapabilityCacheKey, List<VideoSpec>>?) = size > 48
    }

    private fun supportedVideoSpecs(info: androidx.camera.core.CameraInfo, effect: androidx.camera.core.CameraEffect?,
        onlyQuality: androidx.camera.video.Quality? = null): List<VideoSpec> {
        val id = runCatching { Camera2CameraInfo.from(info).cameraId }.getOrNull()
        val caps = androidx.camera.video.Recorder.getVideoCapabilities(info)
        val supportedQualities = caps.getSupportedQualities(androidx.camera.core.DynamicRange.SDR)
        return videoQualities.keys.filter { it in supportedQualities && (onlyQuality == null || it == onlyQuality) }.flatMap { quality ->
            val key = id?.let { VideoCapabilityCacheKey(it, effect != null, quality) }
            key?.let { videoCapabilityCache[it] }?.let { return@flatMap it }
            val preview = Preview.Builder().build()
            val video = strictVideo(quality)
            var healthyProbe = true
            fun session() = androidx.camera.core.SessionConfig.Builder(preview, video).apply { effect?.let(::addEffect) }
            val ranges = runCatching { info.getSupportedFrameRateRanges(session().build()) }
                .onFailure { healthyProbe = false }.getOrDefault(emptySet())
            fun can(spec: VideoSpec) = runCatching { info.isSessionConfigSupported(applyVideoSpec(session(), spec).build()) }
                .onFailure { healthyProbe = false }.getOrDefault(false)
            val base = VideoSpec(quality, null)
            val auto = can(base)
            val known = VideoLowRatePolicy.fixedRates(
                reportsFixed = { android.util.Range(it, it) in ranges },
                supportsConfig = { can(VideoSpec(quality, it)) },
            )
            buildList {
                if (auto || (quality != androidx.camera.video.Quality.SD && ranges.isEmpty())) add(base)
                known.forEach { add(VideoSpec(quality, it)) }
                if (caps.isStabilizationSupported) {
                    if (auto && can(base.copy(stable = true))) add(base.copy(stable = true))
                    known.forEach { VideoSpec(quality, it, true).takeIf(::can)?.let(::add) }
                }
            }.also { if (key != null && healthyProbe && it.isNotEmpty()) videoCapabilityCache[key] = it }
        }
    }

    private var boundVideoFilterRoute: VideoFilterRecovery.Route? = null
    private fun bindVideoCamera(provider: ProcessCameraProvider, forceAuto: Boolean = false) {
        clearFocusFeedback()
        val old = videoEffect
        videoEffect = null
        cameraStreamReady = false
        val active = camera
        active?.cameraInfo?.zoomState?.removeObservers(this)
        active?.cameraInfo?.cameraState?.removeObservers(this)
        binding.previewView.previewStreamState.removeObservers(this)
        binding.root.removeCallbacks(recoverPreview)
        previewUseCase?.setSurfaceProvider(null)
        provider.unbindAll()
        old?.close()
        camera = null
        imageCapture = null
        videoCapture = null
        val preview = Preview.Builder().build().apply { surfaceProvider = binding.previewView.surfaceProvider }
        val accessory = if (usingFrontCamera || videoAuxUltraFailed && pendingRearLens == LensMode.ULTRA_WIDE) null
            else accessoryFor(pendingRearLens)
        val selector = if (usingFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else accessory?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA
        val info = runCatching { selector.filter(provider.availableCameraInfos).firstOrNull() }.getOrNull()
        val key = info?.let { videoPreferenceKey(videoCapabilityKey(it)) }
        val preferred = info?.let(::preferredVideoEntries)
        val preferredLabel = preferred?.first ?: framePrefs.getString("moon_video_quality","1080p")
        val preferredFps = (preferred?.second ?: 30).takeIf { it>0 }
        val stable = preferred?.third ?: false
        val route = VideoFilterRecovery.Route(key ?: if (usingFrontCamera) "front" else pendingRearLens.name,
            preferredLabel, preferredFps, stable, false)
        boundVideoFilterRoute = route
        val requestedFilm = activeVideoFilm()
        val tryingEffect = requestedFilm != null && videoFilterRecovery.canUseEffect(route)
        var filtered: MoonVideoEffect? = null
        try {
            if (requestedFilm != null && tryingEffect) {
                val processor = MoonVideoEffect(requestedFilm) {
                    runOnUiThread {
                        if (!isDestroyed && videoMode && videoEffect != null && videoEffect === filtered) {
                            val hadFilm = activeVideoFilm() != null
                            val wasRecording = recording != null
                            videoFilterRecovery.markFailed(route, wasRecording)
                            refreshVideoDrawerSelection?.invoke()
                            if (wasRecording) stopVideoRecording() else resumeCameraSession(rebind = true)
                            if (hadFilm) showMoonNotice(MoonI18n.tr(this, "当前镜头和规格暂不支持录像滤镜，已切回原片"), Toast.LENGTH_LONG)
                        }
                    }
                }
                processor.strength(cameraFilmStrength())
                filtered = processor
                videoEffect = processor
            }
            val preferredQuality = videoQualities.entries.firstOrNull { it.value == preferredLabel }?.key ?: androidx.camera.video.Quality.FHD
            val exact = if (forceAuto || info == null) emptyList() else supportedVideoSpecs(info,filtered?.effect,preferredQuality)
            val spec = exact.firstOrNull { it.fps == preferredFps && it.stable == stable }
                ?: exact.firstOrNull { it.fps == preferredFps && !it.stable }
                ?: exact.firstOrNull { it.fps == null && !it.stable }
            val safe = androidx.camera.video.QualitySelector.fromOrderedList(listOf(preferredQuality,
                androidx.camera.video.Quality.FHD, androidx.camera.video.Quality.HD, androidx.camera.video.Quality.SD).distinct())
            val video = spec?.let { strictVideo(it.quality) } ?: androidx.camera.video.VideoCapture.withOutput(
                androidx.camera.video.Recorder.Builder().setQualitySelector(safe).build())
            video.targetRotation = cameraTargetRotation
            val group = androidx.camera.core.SessionConfig.Builder(preview,video).apply {
                filtered?.effect?.let(::addEffect)
                spec?.let { applyVideoSpec(this,it) }
            }
            val bound = provider.bindToLifecycle(this,selector,group.build())
            camera = bound
            previewUseCase = preview
            videoCapture = video
            selectedVideoSpec = spec
            selectedVideoSpecKey = videoPreferenceKey(videoCapabilityKey(bound.cameraInfo))
            activeAccessory = accessory
            if (!usingFrontCamera) {
                bound.cameraInfo.zoomState.value?.let { minZoomRatio = it.minZoomRatio; maxZoomRatio = it.maxZoomRatio }
                applyRearLens(bound,pendingRearLens)
            }
            binding.previewView.alpha = 1f
            configureExposure(bound)
            bound.cameraInfo.zoomState.observe(this) { zoom ->
                minZoomRatio = zoom.minZoomRatio
                maxZoomRatio = zoom.maxZoomRatio
                if (usingFrontCamera) updateFrontCameraSelection() else updateLensSelection(zoom.zoomRatio)
            }
            binding.previewView.previewStreamState.observe(this) {
                if (camera !== bound) return@observe
                cameraStreamReady = it == androidx.camera.view.PreviewView.StreamState.STREAMING
                refreshVideoDrawerSelection?.invoke()
                if (cameraStreamReady) {
                    clearHeldPreview(bound)
                    if (recordStartPendingUntil != 0L) {
                        binding.previewView.post { consumePendingRecordingStart(bound) }
                    }
                }
                val size = video.resolutionInfo?.resolution
                if (size != null && cameraStreamReady) {
                    val resolutionLabel = "${minOf(size.width,size.height)}p"
                    Log.i(CAMERA_LOG_TAG, "MOON_VIDEO_PROFILE resolution=${size.width}x${size.height} fixedFps=${spec?.fps ?: 0} filtered=${filtered != null}")
                    binding.qualityButton.contentDescription = MoonI18n.tr(this, "录像规格，$resolutionLabel") +
                        (spec?.fps?.let { " · $it 帧" } ?: " · 自动帧率")
                }
                updateRetroControls()
            }
        } catch (error: Exception) {
            provider.unbindAll()
            filtered?.close()
            videoEffect = null
            Log.w(CAMERA_LOG_TAG, "Unable to bind video", error)
            if (!forceAuto) { bindVideoCamera(provider, forceAuto = true); return }
            if (tryingEffect && videoFilterRecovery.canUseEffect(route)) {
                videoFilterRecovery.markFailed(route, recording = false)
                refreshVideoDrawerSelection?.invoke()
                if (activeVideoFilm() != null)
                    showMoonNotice(MoonI18n.tr(this, "当前录像规格已回退到原片；其他规格仍可使用滤镜"), Toast.LENGTH_LONG)
                bindVideoCamera(provider)
                return
            }
            if (accessory != null) {
                if (pendingRearLens == LensMode.ULTRA_WIDE) videoAuxUltraFailed = true
                pendingRearLens = LensMode.WIDE
                syncZoomShortcuts()
                showMoonNotice(MoonI18n.tr(this, "该辅摄无法用于当前录像，已返回主摄"), Toast.LENGTH_SHORT)
                bindVideoCamera(provider,forceAuto = true)
                return
            }
            showError(MoonI18n.tr(this, "录像暂不可用"), "请尝试关闭本地滤镜、切换镜头，或返回拍照。")
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun toggleVideoRecording(cuePlayed: Boolean = false) {
        if (cuePending) {
            // 开录提示音期间再点快门 = 取消，不能静默吞掉后照常开录。
            cueTicket++
            cuePending = false
            updateRetroControls()
            showMoonNotice(MoonI18n.tr(this, "已取消开始录像"), Toast.LENGTH_SHORT)
            return
        }
        if (drawerOpen) setDrawer(false)
        if (recording != null) { stopVideoRecording(); return }
        if (recordingStopping) { blockNotice("录像正在保存，稍等一下"); return }
        if (!isAppResumed || !isCameraViewVisible() || !videoMode || awaitingAudioPermission) return
        if (usableStorageBytes() < VIDEO_MIN_FREE_BYTES) {
            showError(MoonI18n.tr(this, "存储空间不足"), "剩余空间太少，录像容易中断。腾出空间后再录。")
            return
        }
        if (recordStartPendingUntil != 0L) {
            clearPendingRecordingStart()
            showMoonNotice(MoonI18n.tr(this, "已取消开始录像"), Toast.LENGTH_SHORT)
            return
        }
        val capture = videoCapture
        if (capture == null || !cameraStreamReady) {
            queueRecordingStart()
            return
        }
        val preference = camera?.cameraInfo?.let(::preferredVideoEntries)
        val actual = selectedVideoSpec
        if (VideoLowRatePolicy.needsReselection(preference?.first, preference?.second,
                actual?.quality == androidx.camera.video.Quality.SD, actual?.fps)) {
            showMoonNotice(MoonI18n.tr(this, "当前镜头无法按所选规格录像，请重新选择录像规格。"), Toast.LENGTH_LONG)
            return
        }
        val silent = silentNextVideo
        if (!silent && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            awaitingAudioPermission = true
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val soundBody = retroBody.takeIf { retroChrome }
        if (!cuePlayed && usesCameraSounds()) {
            val delay = (cameraSounds?.beforeRecording(soundBody, retroSoundsEnabled()) ?: 0L)
            if (delay > 0) {
                val ticket = ++cueTicket
                cuePending = true
                updateRetroControls()
                binding.root.postDelayed({
                    if (ticket == cueTicket) {
                        cuePending = false
                        updateRetroControls()
                        if (!isFinishing && !isDestroyed && isAppResumed && isCameraViewVisible() &&
                            videoMode && videoCapture === capture) toggleVideoRecording(cuePlayed = true)
                    }
                }, delay)
                return
            }
        }
        setDrawer(false)
        updateCaptureRotation()
        capture.targetRotation = cameraTargetRotation
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "MOONCAM_VIDEO_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/Moon-Cam-Test/Video")
        }
        val options = androidx.camera.video.MediaStoreOutputOptions.Builder(contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values).build()
        runCatching {
            var draft = capture.output.prepareRecording(this, options)
            if (!silent) draft = draft.withAudioEnabled()
            recording = draft.start(ContextCompat.getMainExecutor(this)) { event ->
                if (isDestroyed || isFinishing) return@start
                when (event) {
                    is androidx.camera.video.VideoRecordEvent.Start -> {
                        Log.i(CAMERA_LOG_TAG, "MOON_RECORD_START")
                        retroRecordingStarted = true
                        binding.videoTimer.text = "● 00:00"
                        updateRetroControls()
                    }
                    is androidx.camera.video.VideoRecordEvent.Status -> {
                        val seconds = event.recordingStats.recordedDurationNanos / 1_000_000_000L
                        binding.videoTimer.text = "● %02d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
                    }
                    is androidx.camera.video.VideoRecordEvent.Finalize -> {
                        recordingStopSeq++
                        recording = null
                        retroRecordingStarted = false
                        recordingStopping = false
                        silentNextVideo = false
                        renderCameraChrome()
                        val saved = !event.hasError() && event.outputResults.outputUri != Uri.EMPTY &&
                            event.recordingStats.recordedDurationNanos > 0L
                        Log.i(CAMERA_LOG_TAG, "MOON_RECORD_FINALIZE saved=$saved error=${event.error} durationNs=${event.recordingStats.recordedDurationNanos}")
                        if (saved) {
                            if (isAppResumed && soundBody != null) cameraSounds?.afterRecording(soundBody, retroSoundsEnabled())
                            showMoonNotice(MoonI18n.tr(this, "录像已保存到相册"), Toast.LENGTH_SHORT)
                        } else if (event.outputResults.outputUri == Uri.EMPTY) {
                            showMoonNotice(MoonI18n.tr(this, "录像中断，未生成文件"), Toast.LENGTH_LONG)
                        } else inspectInterruptedVideo(event.outputResults.outputUri)
                        // saved=false 且 uri 非空时上面已走 inspect 分支核实可读性。
                        if (videoFilterRecovery.consumeAfterFinalize() && videoMode && isCameraViewVisible()) {
                            resumeCameraSession(rebind = true)
                        }
                    }
                }
            }
            renderCameraChrome()
        }.onFailure {
            // A synchronous preparation failure never sends Finalize. Do not leak
            // the explicit one-shot mute into the next recording attempt.
            if (recording == null && silent) {
                silentNextVideo = false
                renderCameraChrome()
            }
            Log.w(CAMERA_LOG_TAG, "MOON_RECORD_PREPARE_FAILED", it)
            showError(MoonI18n.tr(this, "无法开始录像"), "请检查空间、镜头和麦克风设置。")
        }
    }

    private var localDrawerGroup = "收藏"
    private var captureFilmPreviewStrength: Int? = null
    private var localDrawerX = 0

    private fun inspectInterruptedVideo(uri: Uri) {
        galleryExecutor.execute {
            val retriever = android.media.MediaMetadataRetriever()
            val playback = try {
                retriever.setDataSource(this, uri)
                (retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) > 0L &&
                    retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            } catch (_: Exception) { false } finally { runCatching { retriever.release() } }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) showMoonNotice(if (playback) "录像已中断，保留了可读的片段" else "录像已中断，未确认有可播放的文件", Toast.LENGTH_LONG)
            }
        }
    }

    private fun showVideoQuality() {
        if (recordingBlocks()) return
        val info = if (videoMode && camera != null) camera?.cameraInfo else runCatching {
            val selector = if (usingFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
                else {
                    val accessory = accessoryFor(pendingRearLens).takeUnless {
                        videoAuxUltraFailed && pendingRearLens == LensMode.ULTRA_WIDE
                    }
                    accessory?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA
                }
            cameraProvider?.availableCameraInfos?.let { selector.filter(it).firstOrNull() }
        }.getOrNull()
        if (info == null) { showError(MoonI18n.tr(this, "录像规格未就绪"), "请先打开相机，再进入录像规格。"); return }
        val specs = runCatching { supportedVideoSpecs(info, if (videoMode) videoEffect?.effect else null) }.getOrDefault(emptyList())
        if (specs.isEmpty()) { showError(MoonI18n.tr(this, "录像规格未就绪"), "此镜头暂未报告可选组合。"); return }
        val key = videoPreferenceKey(videoCapabilityKey(info))
        val (preferred, fpsValue, stable) = preferredVideoEntries(info)
        val fps = fpsValue.takeIf { it > 0 }
        var selected = selectedVideoSpec?.takeIf { selectedVideoSpecKey == key && videoMode && camera != null && it in specs }
            ?: specs.firstOrNull { videoQualities[it.quality] == preferred && it.fps == fps && it.stable == stable }
            ?: specs.firstOrNull { videoQualities[it.quality] == preferred && !it.stable }
            ?: specs.firstOrNull {
            it.quality == androidx.camera.video.Quality.FHD && it.fps == 30 && !it.stable
        } ?: specs.firstOrNull { it.quality == androidx.camera.video.Quality.FHD && !it.stable } ?: specs.first()
        val retro = if (settingsOpen) null else retroPaletteOrNull()
        val ink = retro?.ink ?: getColor(R.color.chrome_fg)
        val muted = retro?.muted ?: getColor(R.color.muted_white)
        val accent = retro?.accent ?: if (MoonAppearance.isDay(this)) 0xff111111.toInt() else 0xffffffff.toInt()
        val line = retro?.outline ?: getColor(R.color.chrome_line)
        fun px(value: Int) = dp(value.toFloat()).roundToInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22), 0, px(22), px(12))
        }
        fun render() {
            body.removeAllViews()
            fun row(title: String, labels: List<String>, index: Int, choose: (Int) -> Unit) {
                if (body.childCount != 0) body.addView(View(this).apply { setBackgroundColor(line) },
                    LinearLayout.LayoutParams(-1, px(1)).apply { topMargin = px(3) })
                body.addView(TextView(this).apply {
                    text = title; textSize = 12f; setTextColor(muted)
                    setPadding(0, px(10), 0, 0)
                })
                val group = LinearLayout(this)
                labels.forEachIndexed { j, label ->
                    val selectedHere = index == j
                    val option = LinearLayout(this).apply {
                        gravity = Gravity.CENTER; orientation = LinearLayout.VERTICAL
                        isSelected = selectedHere; isFocusable = true
                        contentDescription = MoonI18n.tr(this, title) + "，" + MoonI18n.tr(this, label) + if (selectedHere) MoonI18n.tr(this, "，已选中") else ""
                        setOnClickListener { if (!selectedHere) { choose(j); render() } }
                    }
                    option.addView(TextView(this).apply {
                        text = label; textSize = 13f; gravity = Gravity.CENTER
                        setTextColor(if (selectedHere) accent else ink)
                        if (selectedHere) setTypeface(null, Typeface.BOLD)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(-1, px(36)))
                    option.addView(View(this).apply {
                        if (selectedHere) background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = px(2).toFloat(); setColor(accent)
                        }
                    }, LinearLayout.LayoutParams(px(19), px(2)))
                    group.addView(option, LinearLayout.LayoutParams(0, px(48), 1f))
                }
                body.addView(group, LinearLayout.LayoutParams(-1, -2))
            }
            val qualities = specs.map { it.quality }.distinct()
            row(MoonI18n.tr(this, "清晰度"), qualities.map { VideoLowRatePolicy.displayQuality(videoQualities.getValue(it)) }, qualities.indexOf(selected.quality)) { i ->
                val options = specs.filter { it.quality == qualities[i] }
                selected = options.firstOrNull { it.fps == selected.fps && it.stable == selected.stable }
                    ?: options.firstOrNull { it.fps == 30 && !it.stable }
                    ?: options.firstOrNull { it.fps == null && !it.stable } ?: options.first()
            }
            val rates = specs.filter { it.quality == selected.quality }.map { it.fps }.distinct().sortedBy { it ?: 0 }
            row(MoonI18n.tr(this, "帧率"), rates.map { it?.let { fps -> "$fps fps" } ?: "自动" }, rates.indexOf(selected.fps)) { i ->
                val options = specs.filter { it.quality == selected.quality && it.fps == rates[i] }
                selected = options.firstOrNull { it.stable == selected.stable } ?: options.first()
            }
            val st = specs.filter { it.quality == selected.quality && it.fps == selected.fps }.map { it.stable }.distinct()
            if (true in st) row(MoonI18n.tr(this, "防抖"), st.map { if (it) "开启" else "关闭" }, st.indexOf(selected.stable)) { selected = selected.copy(stable = st[it]) }
        }
        render()
        val scroll = ScrollView(this).apply { addView(body) }
        val sheet = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "录像规格")).setView(scroll).setNegativeButton(MoonI18n.tr(this, "取消"), null)
            .setPositiveButton(MoonI18n.tr(this, "应用")) { _, _ ->
                if (recording != null || recordingStopping) return@setPositiveButton
                framePrefs.edit().putString("moon_video_quality_" + key, videoQualities.getValue(selected.quality))
                    .putInt("moon_video_fps_" + key, selected.fps ?: 0).putBoolean("moon_video_stable_" + key, selected.stable).apply()
                settingsUi.videoQuality.value(VideoLowRatePolicy.displayQuality(videoQualities.getValue(selected.quality)) +
                    (selected.fps?.let { " · $it 帧" } ?: ""))
                if (videoMode && !settingsOpen && (selectedVideoSpecKey != key || selectedVideoSpec != selected))
                    resumeCameraSession(rebind = true)
            }.showMoonConfirmation(this, forceModern = settingsOpen)
        sheet.window?.apply {
            setLayout(min(resources.displayMetrics.widthPixels - px(20), px(480)), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            attributes = attributes.apply { y = max(cameraSafe.bottom, px(12)) }
        }
    }

    private var zoomRequest: Pair<Camera, Float>? = null
    private var zoomScheduled = false
    private fun queueGestureZoom(active: Camera, target: Float) {
        zoomRequest = active to target
        if (zoomScheduled) return
        zoomScheduled = true
        binding.previewView.postOnAnimation {
            zoomScheduled = false
            val latest = zoomRequest.also { zoomRequest = null } ?: return@postOnAnimation
            if (camera === latest.first && cameraStreamReady && !ultraSelected) {
                val zoom = latest.first.cameraInfo.zoomState.value ?: return@postOnAnimation
                val target = PreviewFrameGate.nextZoom(zoom.zoomRatio, latest.second, zoom.minZoomRatio, zoom.maxZoomRatio)
                    ?: return@postOnAnimation
                latest.first.cameraControl.setZoomRatio(target)
            }
        }
    }

    private val hideZoomGesture = Runnable {
        val hud = binding.zoomGestureHUD
        hud.animate().cancel()
        if (!motionEnabled()) {
            hud.visibility = View.GONE
        } else {
            hud.animate().alpha(0f).setDuration(100L).withEndAction {
                hud.visibility = View.GONE
            }.start()
        }
    }

    private var lastZoomHudText: String? = null
    private var lastZoomHudPostAt = 0L
    private var lastZoomHudProgress = -1
    private fun showZoomGesture(active: Camera, requested: Float) {
        if (floatingDirectorZoom && (drawerOpen || binding.cameraDrawer.visibility == View.VISIBLE)) return
        val zoom = active.cameraInfo.zoomState.value ?: return
        val hud = binding.zoomGestureHUD
        // 1.5.21 变焦流畅：每帧只更新变化的文字/进度，不再每帧取消动画、
        // 跑正则、重排隐藏回调（旧实现捏合每帧全做一遍，抢主线程帧预算）。
        if (hud.visibility != View.VISIBLE || hud.alpha < 1f) {
            hud.animate().cancel()
            hud.alpha = 1f
            hud.visibility = View.VISIBLE
        }
        val intrinsic = activeAccessory?.intrinsic ?: 1f
        val effective = requested * intrinsic
        val cleanText = String.format(Locale.US, "%.2f", effective)
            .trimEnd('0').trimEnd('.') + "×"
        if (cleanText != lastZoomHudText) {
            lastZoomHudText = cleanText
            binding.zoomGestureValue.text = cleanText
        }
        val fraction = if (zoom.maxZoomRatio > zoom.minZoomRatio && zoom.minZoomRatio > 0f)
            kotlin.math.ln(requested / zoom.minZoomRatio) / kotlin.math.ln(zoom.maxZoomRatio / zoom.minZoomRatio) else 0f
        val progress = (fraction.coerceIn(0f, 1f) * 1000f).roundToInt()
        if (progress != lastZoomHudProgress) {
            lastZoomHudProgress = progress
            binding.zoomGestureProgress.progress = progress
        }
        // 卡顿专项（1.5.26）：捏合每帧 remove+post 回调改 250ms 节流。
        val nowMs = android.os.SystemClock.uptimeMillis()
        if (nowMs - lastZoomHudPostAt >= 250L) {
            lastZoomHudPostAt = nowMs
            hud.removeCallbacks(hideZoomGesture)
            hud.postDelayed(hideZoomGesture, 850L)
        }
    }

    private fun configureZoomRail() {
        val row = binding.lensSelector
        val keys = listOf<View>(binding.lensUltraWideButton, binding.lensWideButton, binding.lensCropButton)
        var down = 0f
        var start = 1f
        var dragged = false
        var gestureCamera: Camera? = null
        val touch = View.OnTouchListener { view, e ->
            val active = camera
            val available = active != null && cameraStreamReady && minZoomRatio < maxZoomRatio && !ultraSelected
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                gestureCamera = if (available) active else null
                down = e.rawX
                start = active?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                dragged = false
                // Blank/divider space has no default click handler to retain this gesture.
                return@OnTouchListener available && view === row
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                val consume = dragged || (view === row && gestureCamera != null)
                row.parent?.requestDisallowInterceptTouchEvent(false)
                dragged = false
                gestureCamera = null
                return@OnTouchListener consume
            }
            if (!available || active == null || active !== gestureCamera) {
                // Do not apply the old anchor ratio to a newly bound lens.
                return@OnTouchListener dragged || view === row
            }
            if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = e.rawX - down
                if (abs(dx) > dp(8f)) dragged = true
                if (dragged) {
                    lensMode = LensMode.CUSTOM
                    val target = (start * kotlin.math.exp(dx / dp(145f))).coerceIn(minZoomRatio, maxZoomRatio)
                    row.parent?.requestDisallowInterceptTouchEvent(true)
                    showZoomGesture(active, target)
                    queueGestureZoom(active, target)
                }
            }
            dragged || view === row
        }
        keys.forEach { it.setOnTouchListener(touch) }
        row.setOnTouchListener(touch)
    }

    private var recordingStopSeq = 0
    private fun stopVideoRecording() {
        val active = recording ?: return
        if (!recordingStopping) {
            recordingStopping = true
            renderCameraChrome()
            showMoonNotice(MoonI18n.tr(this, "正在保存录像…"), Toast.LENGTH_SHORT)
            // Finalize 永不到达时不能永久卡在「录像中」：超时释放状态并明说去相册确认。
            val seq = ++recordingStopSeq
            binding.root.postDelayed({
                if (seq == recordingStopSeq && recordingStopping && !isDestroyed) {
                    recording = null
                    recordingStopping = false
                    retroRecordingStarted = false
                    silentNextVideo = false
                    renderCameraChrome()
                    showMoonNotice(MoonI18n.tr(this, "录像保存超时，请到相册确认这段视频"), Toast.LENGTH_LONG)
                    if (videoMode && isCameraViewVisible()) resumeCameraSession(rebind = true)
                }
            }, 20_000L)
            active.stop()
        }
    }

    private fun currentCaptureFlow(): CaptureFlow =
        CaptureFlow.resolve(ultraSelected, photoFilm().takeUnless { directCapture }, { null }, { false }) {
            budgetStore.canReserve(photoQuality, it)
        }

    private fun finishShutter() {
        if (shutterGate.busy) MoonCaptureTrace.log(this, "shutter-finish",
            "busyMs=" + (SystemClock.elapsedRealtime() - shutterBusySinceMs))
        MoonDiagUpload.upload(this, "shutter-finish")
        shutterBusySinceMs = 0L
        val exit = shutterGate.finish()
        directorLivePose?.suspendFrames(false)
        if (directorPoseKey != null && !isDestroyed && !isFinishing) syncDirectorOverlay()
        if (exit == null && camera != null && framedStill()) scheduleStillViewportUpdate()
        if (isDestroyed || isFinishing) return
        binding.shutterButton.isEnabled = true
        updateRetroControls()
        imageCapture?.targetRotation = cameraTargetRotation
        if (!isAppResumed || !isCameraViewVisible()) return
        if (exit != null) exit()
        else if (camera == null || imageCapture == null) resumeCameraSession()
        else if (!cameraStreamReady || camera?.cameraInfo?.cameraState?.value?.error != null)
            schedulePreviewRecovery(CAMERA_ERROR_RECOVERY_DELAY_MS, "preview interrupted during shutter")
    }

    private fun deferCameraExit(action: () -> Unit): Boolean {
        if (!shutterGate.deferExit(action)) return false
        MoonCaptureTrace.log(this, "defer-exit",
            "busyMs=" + (SystemClock.elapsedRealtime() - shutterBusySinceMs))
        showMoonNotice(MoonI18n.tr(this, "上一张还在保存中，保存完成后自动打开"), Toast.LENGTH_SHORT)
        return true
    }

    /** 静默守卫统一给一句反馈（节流，避免连点刷屏）。 */
    private fun blockNotice(message: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBlockNoticeAt < 1_500L) return
        lastBlockNoticeAt = now
        showMoonNotice(message, Toast.LENGTH_SHORT)
    }

    private fun usableStorageBytes(): Long = runCatching {
        android.os.StatFs(filesDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    private fun recordingBlocks(): Boolean {
        if (recording == null && !recordingStopping) return false
        blockNotice("正在录像，先结束录像再操作")
        return true
    }

    private fun capturePhoto(localOnly: Boolean = false, compatAttempt: Int = 0) {
        if (directorOneShot.armed) {
            stopDirectorOneShot()
            syncDirectorOverlay()
        }
        if (drawerOpen) setDrawer(false)
        if (!isCameraViewVisible() || !binding.shutterButton.isEnabled || camera == null || !cameraStreamReady || shutterGate.busy) {
            if (isCameraViewVisible()) blockNotice(
                if (shutterGate.busy) "上一张还在处理，稍等一下" else "相机还没准备好，稍等一下")
            return
        }
        if (usableStorageBytes() < PHOTO_MIN_FREE_BYTES) {
            showError(MoonI18n.tr(this, "存储空间不足"), "剩余空间太少，这张拍了也存不下。腾出空间后再拍。")
            return
        }
        val shutterTappedAt = SystemClock.elapsedRealtime()
        val flow = currentCaptureFlow()
        val preparedProvider = if (directCapture && !localOnly) editingProvider() else null
        val authorizedRevision = preparedProvider?.let(::imageConfigRevision)
        val skipAiReason = when {
            !directCapture || localOnly -> null
            preparedProvider == null -> "尚未配置图像服务"
            !budgetAllows(activeImageQuality(preparedProvider), preparedProvider) -> "冲洗额度不足或无法核验"
            else -> null
        }
        val directProvider = preparedProvider.takeIf { skipAiReason == null }
        if (directProvider != null && authorizedRevision != null) {
            // 同意键含官方/自备与模型、分辨率：先同意自备再开官方、或 1K 改 4K，都要重新确认扣点。
            val acknowledged = "charge_consent_revision_" + directProvider.name +
                if (MoonCloud.enabled(this))
                    "_cloud_" + MoonCloud.model(this).id + "_" + MoonCloud.resolution(this)
                else "_self_" + activeImageModel(directProvider) + "_" + aiDirectResolution().longEdge
            if (framePrefs.getString(acknowledged, null) != authorizedRevision) {
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "启用 AI 直出"))
                    .setMessage(MoonI18n.tr(this, if (MoonSaveOptions.keepDirectOriginal(this)) {
                        if (MoonCloud.enabled(this))
                            "按下快门会先保存原片，再发到官方冲洗（${MoonCloud.model(this).label} · ${MoonCloud.resolution(this)}），每张扣 ${MoonCloud.pointsFor(this)} 点，失败自动退点。原片不覆盖。"
                        else "按下快门会先保存原片，再向 ${directProvider.displayName} · ${activeImageModel(directProvider)} 发送一份图片副本。服务可能收费，实际以服务商账单为准。"
                    } else {
                        if (MoonCloud.enabled(this))
                            "已按设置不保留原图：按下快门直接发到官方冲洗（${MoonCloud.model(this).label} · ${MoonCloud.resolution(this)}），每张扣 ${MoonCloud.pointsFor(this)} 点，失败自动退点。原图不进相册，生成失败也找不回。"
                        else "已按设置不保留原图：按下快门直接向 ${directProvider.displayName} · ${activeImageModel(directProvider)} 发送照片。原图不进相册，生成失败也找不回。服务可能收费，实际以服务商账单为准。"
                    }))
                    .setPositiveButton(MoonI18n.tr(this, "确认并拍摄")) { _, _ ->
                        if (editingProvider() == directProvider &&
                            imageConfigRevision(directProvider) == authorizedRevision && directCapture) {
                            framePrefs.edit().putString(acknowledged, authorizedRevision).apply()
                            // This is the shoot-and-send action named on the confirmed button.
                            capturePhoto()
                        } else showMoonNotice(MoonI18n.tr(this, "服务配置或拍摄模式已变化，请重试"), Toast.LENGTH_SHORT)
                    }.setNeutralButton(MoonI18n.tr(this, "仅拍原片")) { _, _ -> capturePhoto(localOnly = true) }
                    .setNegativeButton(MoonI18n.tr(this, "取消"), null).showMoonConfirmation(this, forceModern = settingsOpen)
                return
            }
        }
        val requested200 = !directCapture && flow.kind == CaptureFlow.Kind.ULTRA
        val capture = imageCapture ?: return
        // Freeze the physical direction at the shutter; no saved-photo callback reads a newer bearing.
        updateCaptureRotation()
        val stillTargetRotation = cameraTargetRotation
        val lensRotation = if (stillTargetRotation == Surface.ROTATION_90 || stillTargetRotation == Surface.ROTATION_270) {
            camera?.cameraInfo?.let { info -> runCatching {
                info.getSensorRotationDegrees(stillTargetRotation) to info.getSensorRotationDegrees(Surface.ROTATION_0)
            }.getOrNull() }
        } else null
        capture.targetRotation = stillTargetRotation
        val capturedFilm = flow.film.takeUnless { directCapture }
        val instantTicket = retroChrome && retroBody == RetroCameraBody.INSTANT && motionEnabled()
        val capturedFilmStrength = captureFilmPreviewStrength ?: cameraFilmStrength()
        val capturedLook = photoLook
        val capturedQuality = photoQuality
        val capturedOutputLongEdge = directProvider?.let { aiDirectResolution().longEdge }
        val dateImprint = if (retroChrome && !directCapture && capturedFilm != null &&
            framePrefs.getBoolean("retro_date_${retroBody.name}",false))
            java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("uuuu.MM.dd",Locale.US))
        else null
        val handoffPreset: GradePreset? = null
        // 无默认时不冒充第一条：capturedPreset 为空，走跟随相机影调。
        val capturedPreset = if (directProvider != null) gradePresets.selectedOrNull() else null
        val capturedPresetId = capturedPreset?.let(::coverId)
        val capturedRecipe = capturedPreset?.let { GradePresetStore.resolve(it, capturedLook) }
            ?: GradePresetStore.cameraRecipe(capturedLook)
        val file = runCatching {
            File.createTempFile("capture_", ".jpg", File(filesDir, "pending").apply { mkdirs() })
        }.onFailure { Log.w(CAMERA_LOG_TAG, "Unable to create shutter staging file", it) }.getOrNull()
        if (file == null) {
            showError(MoonI18n.tr(this, "无法保存原片"), "手机无法创建拍摄文件，请先检查可用存储空间。")
            return
        }
        check(shutterGate.begin())
        shutterBusySinceMs = SystemClock.elapsedRealtime()
        captureStage = "submitted"
        MoonCaptureTrace.log(this, "shutter-begin",
            "direct=" + directCapture + " profile=" + captureProfile +
                " ext=" + extensionModeName(activeExtensionMode) +
                " attempt=" + compatAttempt + " " +
                MoonCaptureCompat.describe(this, captureProfile, usingFrontCamera))
        // Hard cap on an INDEPENDENT thread: busy must never outlive the cap
        // whatever hangs — CameraX callback, MediaStore IO, or the main
        // Looper itself (a Handler.postDelayed watchdog never fires when the
        // main thread is blocked, which is exactly the Flyme failure mode).
        // Clear busy here in the background, then surface the error on UI.
        val watchdogSeq = ++shutterCaptureSeq
        var watchdogExtended = false
        lateinit var watchdogTask: Runnable
        watchdogTask = Runnable {
            // Saving legitimately takes longer (MediaStore fallback chain
            // is up to ~24s on a hung OEM provider); only the no-callback
            // stages get the hard 12s cap, saving gets one extension.
            if (watchdogSeq == shutterCaptureSeq && shutterGate.busy &&
                !watchdogExtended && captureStage in setOf("saving", "callback-saved")) {
                watchdogExtended = true
                MoonCaptureTrace.log(this, "watchdog-extend", "stage=" + captureStage)
                shutterWatchdog.schedule(watchdogTask, 20_000L, TimeUnit.MILLISECONDS)
                return@Runnable
            }
            if (watchdogSeq == shutterCaptureSeq && shutterGate.busy) {
                shutterCaptureSeq++
                val stage = captureStage
                MoonCaptureTrace.log(this, "watchdog-fire",
                    "stage=" + stage + " stagedBytes=" + file.length())
                runCatching { MoonErrorLog.record(this, "capture-watchdog",
                    "stage=" + stage + " stagedBytes=" + file.length()) }
                MoonDiagUpload.upload(this, "watchdog-" + stage)
                val exit = shutterGate.finish()
                if (file.isFile && file.length() > 0) {
                    Thread({
                        runCatching {
                            prepareCapturedPhoto(file, capturedLook, capturedQuality, null,
                                capturedRecipe, skipAiReason = "拍摄响应超时，只保存原片")
                        }.onFailure {
                            MoonCaptureTrace.log(this, "watchdog-rescue-failed",
                                it.javaClass.simpleName + ": " + it.message)
                        }
                    }, "moon-capture-rescue").start()
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    binding.shutterButton.isEnabled = true
                    updateRetroControls()
                    showError(MoonI18n.tr(this, "拍摄超时"),
                        "这张照片卡在「" + stage + "」阶段超过 " + (SHUTTER_BUSY_CAP_MS / 1000) +
                            " 秒，已释放快门，未提交冲洗、不扣点。原片如已拍到会自动存回相册。" +
                            "请把设置里的错误报告发回定位。")
                    exit?.invoke()
                }
            }
        }
        shutterWatchdog.schedule(watchdogTask, SHUTTER_BUSY_CAP_MS, TimeUnit.MILLISECONDS)
        directorLivePose?.suspendFrames(true)
        cancelPreviewRecovery()
        binding.shutterButton.isEnabled = false
        val maxMode = ultraSupport?.takeIf { requested200 && it.maxPixelMode }
        if (maxMode != null && Build.VERSION.SDK_INT >= 31) {
            try {
                logShutterTiming("submitted", shutterTappedAt, "max_pixel")
                startMaxPixelCapture(maxMode, file, capturedLook, capturedQuality, capturedRecipe,
                    handoffPreset, stillTargetRotation, shutterTappedAt)
                showShutterPress()
            } catch (error: Exception) {
                handleCaptureFailure(file, true, error)
            }
            return
        }
        val timingMode = "camerax_${capture.captureMode}"
        var exposureNotified = false // callbacks arrive on cameraExecutor
        fun reportExposure() {
            if (!exposureNotified) {
                exposureNotified = true
                runOnUiThread { showExposureFeedback() }
            }
        }
        // Quality pack: HDR profile brackets +/-2 EV for Mertens fusion;
        // low-light without OEM night extension stacks frames for denoise;
        // portrait without OEM bokeh gets subject-protected blur after capture.
        val qualityKind = when {
            requested200 || directCapture || flashMode != ImageCapture.FLASH_MODE_OFF -> "single"
            captureProfile == OriginalCaptureProfile.HDR -> "hdr"
            captureProfile == OriginalCaptureProfile.LOW_LIGHT &&
                activeExtensionMode != ExtensionMode.NIGHT -> "denoise"
            captureProfile == OriginalCaptureProfile.PORTRAIT &&
                activeExtensionMode != ExtensionMode.BOKEH -> "portrait"
            else -> "single"
        }
        val frameCount = when (qualityKind) { "hdr" -> 3; "denoise" -> 4; else -> 1 }
        if (qualityKind == "single" && !requested200 && captureProfile in setOf(
                OriginalCaptureProfile.HDR, OriginalCaptureProfile.LOW_LIGHT, OriginalCaptureProfile.PORTRAIT) &&
            (flashMode != ImageCapture.FLASH_MODE_OFF || directCapture)) {
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastQualityNoticeAt > 60_000L) {
                lastQualityNoticeAt = nowMs
                showMoonNotice(
                    if (directCapture) "AI 直出下本次单张拍摄，不做多帧画质融合"
                    else "闪光灯下本次单张拍摄，不做多帧画质融合", Toast.LENGTH_SHORT)
            }
        }
        val frameFiles = mutableListOf(file)
        repeat(frameCount - 1) {
            runCatching {
                File.createTempFile("capture_frame_", ".jpg", File(filesDir, "pending").apply { mkdirs() })
            }.getOrNull()?.let { frameFiles.add(it) }
        }
        val baseExposureIndex = exposureIndex
        fun bracketIndex(frame: Int): Int {
            if (qualityKind != "hdr" || exposureStep <= 0f) return baseExposureIndex
            val ev = listOf(-2f, 0f, 2f).getOrElse(frame) { 0f }
            return (baseExposureIndex + kotlin.math.round(ev / exposureStep).toInt())
                .coerceIn(exposureMin, exposureMax)
        }
        fun finishQualityCapture(collected: List<File>) {
            MoonCaptureTrace.log(this, "frames-collected",
                "kind=" + qualityKind + " frames=" + collected.size + "/" + frameCount +
                    " seqOk=" + (watchdogSeq == shutterCaptureSeq))
            if (watchdogSeq != shutterCaptureSeq) {
                // Watchdog already released the shutter; a late callback must
                // still save the plain original (same display name dedupes
                // against the watchdog rescue), never silently drop it.
                val plain = collected.getOrElse(collected.size / 2) { collected.firstOrNull() }
                if (plain != null && plain.isFile && plain.length() > 0) {
                    Thread({
                        runCatching {
                            prepareCapturedPhoto(plain, capturedLook, capturedQuality, null,
                                capturedRecipe, skipAiReason = "拍摄响应超时，只保存原片")
                        }
                        collected.filter { it !== plain }.forEach { it.delete() }
                    }, "moon-capture-late-save").start()
                }
                return
            }
            if (collected.size < frameCount) showMoonNotice(
                "有 ${frameCount - collected.size} 帧没拍成，已用其余帧出图", Toast.LENGTH_SHORT)
            if (qualityKind == "hdr") runCatching {
                camera?.cameraControl?.setExposureCompensationIndex(baseExposureIndex)
            }
            runOnUiThread { showCapturedShutterFeedback() }
            // Save-first: the plain original lands in the gallery and the
            // shutter releases BEFORE any multi-frame merge. Merge runs in
            // the background and overwrites the saved original only on
            // success; a hung/slow merge can never block saving again.
            val plain = when (qualityKind) {
                "hdr" -> collected.getOrElse(collected.size / 2) { collected.first() }
                else -> collected.first()
            }
            val saveTask = Runnable {
                captureStage = "saving"
                try {
                    ImageUtils.correctLandscapeCaptureOrientation(plain, stillTargetRotation,
                        lensRotation?.first, lensRotation?.second)
                    // Keep merge inputs: copies survive prepareCapturedPhoto
                    // deleting the plain staging file.
                    val mergeInputs = if (qualityKind == "single") emptyList() else
                        collected.mapNotNull { frame ->
                            runCatching {
                                val copy = File.createTempFile("quality_frame_", ".jpg",
                                    File(filesDir, "pending").apply { mkdirs() })
                                frame.copyTo(copy, overwrite = true)
                                ImageUtils.correctLandscapeCaptureOrientation(copy,
                                    stillTargetRotation, lensRotation?.first, lensRotation?.second)
                                copy
                            }.getOrNull()
                        }
                    collected.filter { it !== plain }.forEach { it.delete() }
                    val belowTarget = requested200 && !verify200(plain)
                    if (belowTarget) {
                        runOnUiThread { disable200("这张未达到 200 MP：已按实际尺寸保存原片，并退出 200 MP") }
                    }
                    val originalUri = prepareCapturedPhoto(plain, capturedLook, capturedQuality,
                        directProvider, capturedRecipe, capturedFilm,
                        localFilmStrength = capturedFilmStrength, authorizedRevision = authorizedRevision,
                        skipAiReason = skipAiReason, presetId = capturedPresetId,
                        instantPrint = instantTicket, dateImprint = dateImprint,
                        outputLongEdge = capturedOutputLongEdge)
                    if (belowTarget) runOnUiThread { if (!ultraSelected) resumeCameraSession(rebind = true) }
                    if (mergeInputs.isNotEmpty() && originalUri != null) {
                        qualityExecutor.execute {
                            val mergeStarted = SystemClock.elapsedRealtime()
                            MoonCaptureTrace.log(this, "merge-start", "kind=" + qualityKind)
                            val merged = File.createTempFile("quality_merged_", ".jpg",
                                File(filesDir, "pending").apply { mkdirs() })
                            val ok = runCatching {
                                when (qualityKind) {
                                    "hdr" -> MoonQualityCapture.mergeMertens(mergeInputs, merged)
                                    "denoise" -> MoonQualityCapture.mergeDenoise(mergeInputs, merged)
                                    "portrait" -> {
                                        mergeInputs.first().copyTo(merged, overwrite = true)
                                        MoonQualityCapture.portraitBlur(merged)
                                    }
                                    else -> false
                                }
                            }.getOrDefault(false)
                            MoonCaptureTrace.log(this, "merge-done",
                                "kind=" + qualityKind + " ok=" + ok +
                                    " ms=" + (SystemClock.elapsedRealtime() - mergeStarted))
                            if (ok && merged.isFile && merged.length() > 0) {
                                val replaced = runCatching {
                                    GallerySaver.overwriteEditedFile(this, originalUri, merged,
                                        mergeInputs.first())
                                }.isSuccess
                                MoonCaptureTrace.log(this, "merge-overwrite", "ok=" + replaced)
                                runOnUiThread {
                                    if (!isDestroyed) {
                                        loadPhotoLibrary(preferredUri = originalUri)
                                        if (!replaced) showMoonNotice(
                                            "画质合并没写回，已保留单张原片", Toast.LENGTH_SHORT)
                                    }
                                }
                            } else runOnUiThread {
                                if (!isDestroyed) showMoonNotice(
                                    "多帧合并没成功，已按单张原片保存", Toast.LENGTH_SHORT)
                            }
                            mergeInputs.forEach { it.delete() }
                            merged.delete()
                        }
                    } else mergeInputs.forEach { it.delete() }
                } catch (error: Throwable) {
                    Log.e(CAMERA_LOG_TAG, "Capture save failed", error)
                    MoonCaptureTrace.log(this, "save-task-failed",
                        error.javaClass.simpleName + ": " + error.message)
                    runCatching { MoonErrorLog.record(this@MainActivity, "capture-process",
                        "${error.javaClass.simpleName}: ${error.message}") }
                    runOnUiThread {
                        finishShutter()
                        if (!isDestroyed) showError(MoonI18n.tr(this, "保存失败"),
                            MoonI18n.tr(this, "这张照片未能保存，未提交冲洗、不扣点。请再拍一次。\n\n原因：") +
                                error.javaClass.simpleName + ": " + error.message)
                    }
                }
            }
            Thread(saveTask, "moon-capture-save").start()
        }
        lateinit var shootFrame: (Int) -> Unit
        shootFrame = { frame ->
            if (qualityKind == "hdr") runCatching {
                camera?.cameraControl?.setExposureCompensationIndex(bracketIndex(frame))
            }
            val shoot = {
                try {
                    if (activeCompatLevel >= MoonCaptureCompat.LEVEL_MINIMAL && !requested200) {
                        // Minimal pipeline: in-memory callback. No output
                        // file for the HAL/MediaStore to stall on; bytes
                        // land in app storage first, album copy is async.
                        capture.takePicture(cameraExecutor,
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureStarted() {
                                    captureStage = "exposing"
                                    reportExposure()
                                }
                                override fun onCaptureSuccess(image: androidx.camera.core.ImageProxy) {
                                    captureStage = "callback-saved"
                                    MoonCaptureTrace.log(this@MainActivity, "callback-memory",
                                        "frame=" + frame + " rotation=" + image.imageInfo.rotationDegrees)
                                    try {
                                        val buffer = image.planes[0].buffer
                                        val bytes = ByteArray(buffer.remaining())
                                        buffer.get(bytes)
                                        frameFiles[frame].writeBytes(bytes)
                                        runCatching {
                                            val exif = androidx.exifinterface.media.ExifInterface(
                                                frameFiles[frame].absolutePath)
                                            exif.setAttribute(
                                                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                                                when (image.imageInfo.rotationDegrees) {
                                                    90 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90
                                                    180 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180
                                                    270 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270
                                                    else -> androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                                                }.toString())
                                            exif.saveAttributes()
                                        }
                                    } finally {
                                        image.close()
                                    }
                                    reportExposure()
                                    if (frame + 1 < frameFiles.size) shootFrame(frame + 1)
                                    else finishQualityCapture(frameFiles.toList())
                                }
                                override fun onError(exception: ImageCaptureException) {
                                    captureStage = "callback-error"
                                    MoonCaptureTrace.log(this@MainActivity, "callback-error",
                                        "frame=" + frame + " code=" + exception.imageCaptureError +
                                            " memory=true")
                                    if (watchdogSeq != shutterCaptureSeq) return
                                    if (frame > 0) finishQualityCapture(frameFiles.take(frame))
                                    else {
                                        frameFiles.filter { it !== file }.forEach { it.delete() }
                                        handleCaptureFailure(file, requested200, exception)
                                    }
                                }
                            })
                    } else if (activeRawJpeg && frameCount == 1) {
                        // RAW_JPEG dual save: JPEG original first (finish as
                        // soon as it lands), DNG archived after; a RAW-side
                        // failure never fails the photo.
                        val rawFile = File.createTempFile("capture_raw_", ".dng",
                            File(filesDir, "pending").apply { mkdirs() })
                        val jpegDone = java.util.concurrent.atomic.AtomicBoolean(false)
                        val rawDone = java.util.concurrent.atomic.AtomicBoolean(false)
                        fun archiveRaw() {
                            if (!rawDone.compareAndSet(false, true)) return
                            Thread({
                                val ok = rawFile.isFile && rawFile.length() > 0 && runCatching {
                                    GallerySaver.saveDngFile(this@MainActivity, rawFile,
                                        "MOONCAM_RAW_" + System.currentTimeMillis() + ".dng")
                                }.isSuccess
                                MoonCaptureTrace.log(this@MainActivity, "raw-dual-archive",
                                    "ok=" + ok + " bytes=" + rawFile.length())
                                rawFile.delete()
                                if (!ok) runOnUiThread {
                                    if (!isDestroyed) showMoonNotice(
                                        "RAW 文件没存上，已保留 JPEG 原片", Toast.LENGTH_SHORT)
                                }
                            }, "moon-raw-archive").start()
                        }
                        capture.takePicture(
                            ImageCapture.OutputFileOptions.Builder(rawFile).build(),
                            ImageCapture.OutputFileOptions.Builder(frameFiles[frame]).build(),
                            cameraExecutor,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onCaptureStarted() {
                                    captureStage = "exposing"
                                    logShutterTiming("exposure_start", shutterTappedAt, timingMode)
                                    reportExposure()
                                }
                                override fun onCaptureProcessProgressed(progress: Int) {
                                    captureStage = "processing"
                                    MoonCaptureTrace.log(this@MainActivity,
                                        "capture-progress", "value=" + progress)
                                }
                                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                    if (output.imageFormat == ImageCapture.OUTPUT_FORMAT_RAW) {
                                        archiveRaw()
                                        return
                                    }
                                    captureStage = "callback-saved"
                                    MoonCaptureTrace.log(this@MainActivity, "callback-saved",
                                        "frame=" + frame + " rawDual=true ms=" +
                                            (SystemClock.elapsedRealtime() - shutterTappedAt))
                                    reportExposure()
                                    if (jpegDone.compareAndSet(false, true)) {
                                        finishQualityCapture(frameFiles.toList())
                                    }
                                }
                                override fun onError(exception: ImageCaptureException) {
                                    if (jpegDone.get()) {
                                        // JPEG already saved; only the RAW side failed.
                                        archiveRaw()
                                        return
                                    }
                                    captureStage = "callback-error"
                                    MoonCaptureTrace.log(this@MainActivity, "callback-error",
                                        "frame=" + frame + " code=" + exception.imageCaptureError +
                                            " rawDual=true")
                                    rawFile.delete()
                                    if (watchdogSeq != shutterCaptureSeq) return
                                    handleCaptureFailure(file, requested200, exception)
                                }
                            })
                    } else capture.takePicture(
                        ImageCapture.OutputFileOptions.Builder(frameFiles[frame]).build(),
                        // Callback off the main thread: a blocked main Looper
                        // must not swallow the capture result.
                        cameraExecutor,
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onCaptureStarted() {
                                captureStage = "exposing"
                                logShutterTiming("exposure_start", shutterTappedAt, timingMode)
                                reportExposure()
                            }
                            override fun onCaptureProcessProgressed(progress: Int) {
                                // OEM night/HDR processing progress (0-100).
                                captureStage = "processing"
                                MoonCaptureTrace.log(this@MainActivity,
                                    "capture-progress", "value=" + progress)
                            }
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                captureStage = "callback-saved"
                                if (frame == 0 && activeExtensionMode != ExtensionMode.NONE) {
                                    MoonCaptureCompat.markExtensionProven(
                                        this@MainActivity, captureProfile, usingFrontCamera)
                                }
                                MoonCaptureTrace.log(this@MainActivity, "callback-saved",
                                    "frame=" + frame + " ms=" +
                                        (SystemClock.elapsedRealtime() - shutterTappedAt))
                                logShutterTiming("staged_jpeg", shutterTappedAt, timingMode)
                                reportExposure()
                                if (frame + 1 < frameFiles.size) shootFrame(frame + 1)
                                else finishQualityCapture(frameFiles.toList())
                            }
                            override fun onError(exception: ImageCaptureException) {
                                captureStage = "callback-error"
                                MoonCaptureTrace.log(this@MainActivity, "callback-error",
                                    "frame=" + frame + " code=" + exception.imageCaptureError)
                                if (watchdogSeq != shutterCaptureSeq) return // watchdog handled it
                                logShutterTiming("failed", shutterTappedAt, timingMode)
                                if (frame > 0) {
                                    // Keep the frames already collected.
                                    finishQualityCapture(frameFiles.take(frame))
                                } else {
                                    frameFiles.filter { it !== file }.forEach { it.delete() }
                                    handleCaptureFailure(file, requested200, exception)
                                }
                            }
                        }
                    )
                } catch (error: Exception) {
                    if (frame > 0) finishQualityCapture(frameFiles.take(frame))
                    else {
                        frameFiles.filter { it !== file }.forEach { it.delete() }
                        handleCaptureFailure(file, requested200, error)
                    }
                }
            }
            // Let exposure compensation settle between bracket frames.
            if (qualityKind == "hdr") binding.root.postDelayed({ shoot() }, 300L) else shoot()
        }
        try {
            logShutterTiming("submitted", shutterTappedAt, timingMode + "_" + qualityKind)
            if (simulateHangOnce && compatAttempt == 0) {
                simulateHangOnce = false
                MoonCaptureTrace.log(this, "compat-simulate-hang", "no takePicture submitted")
            } else shootFrame(0)
            // Compat degrade ladder: no callback within the window means
            // this device's pipeline (OEM extension / Ultra HDR / tuned
            // sizes) accepted the shot and went silent. Degrade one level,
            // remember it for this device+profile, rebind plain and retake
            // once automatically — the user just sees a brief notice.
            if (compatAttempt < MoonCaptureCompat.LEVEL_MINIMAL && !requested200) shutterWatchdog.schedule({
                if (watchdogSeq == shutterCaptureSeq && MoonCaptureCompat.shouldDegrade(
                        shutterGate.busy, captureStage,
                        compatAttempt >= MoonCaptureCompat.LEVEL_MINIMAL, requested200)) {
                    shutterCaptureSeq++
                    val hungStage = captureStage
                    val newLevel = MoonCaptureCompat.recordHang(
                        this, captureProfile, usingFrontCamera)
                    suppressExtensionsForRecovery = true
                    suspendDeviceSizes = true
                    standardResolutionOnly = true
                    MoonCaptureTrace.log(this, "compat-degrade",
                        "stage=" + hungStage + " newLevel=" + newLevel +
                            " ext=" + extensionModeName(activeExtensionMode))
                    runCatching { MoonErrorLog.record(this, "capture-compat-degrade",
                        "stage=" + hungStage + " level=" + newLevel + " " +
                            MoonCaptureCompat.describe(this, captureProfile, usingFrontCamera)) }
                    val exit = shutterGate.finish()
                    runOnUiThread {
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        binding.shutterButton.isEnabled = true
                        updateRetroControls()
                        showMoonNotice(MoonI18n.tr(this, "这台手机的拍摄管线没响应，已切换兼容模式自动重拍"),
                            Toast.LENGTH_SHORT)
                        exit?.invoke()
                        if (!isAppResumed || !isCameraViewVisible()) return@runOnUiThread
                        bindCamera()
                        val deadline = SystemClock.elapsedRealtime() + 5_000L
                        lateinit var retry: Runnable
                        retry = Runnable {
                            if (isDestroyed || isFinishing || !isAppResumed ||
                                !isCameraViewVisible()) return@Runnable
                            if (cameraStreamReady && camera != null && !shutterGate.busy) {
                                capturePhoto(localOnly, compatAttempt = compatAttempt + 1)
                            } else if (SystemClock.elapsedRealtime() < deadline) {
                                binding.root.postDelayed(retry, 200L)
                            } else {
                                showError(MoonI18n.tr(this, "拍摄超时"),
                                    "兼容模式重拍未能启动（阶段 compat-retry），未提交冲洗、不扣点。" +
                                        "请把设置里的错误报告发回定位。")
                            }
                        }
                        binding.root.postDelayed(retry, 300L)
                    }
                }
            }, MoonCaptureCompat.CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            showShutterPress()
            if (directorPoseKey != null) syncDirectorOverlay()
            updateRetroControls()
        } catch (error: Exception) {
            frameFiles.filter { it !== file }.forEach { it.delete() }
            handleCaptureFailure(file, requested200, error)
        }
    }

    private fun handleCaptureFailure(file: File, requested200: Boolean, error: Exception) {
        file.delete()
        val code = (error as? ImageCaptureException)?.imageCaptureError
        Log.e(CAMERA_LOG_TAG, "Still capture failed, CameraX code=$code", error)
        runOnUiThread {
            val storageError = code == ImageCapture.ERROR_FILE_IO
            if (!storageError && !requested200) {
                MoonCaptureCompat.recordAtLeast(this, captureProfile, usingFrontCamera,
                    MoonCaptureCompat.LEVEL_PLAIN)
                suppressExtensionsForRecovery = true
                suspendDeviceSizes = true
                standardResolutionOnly = true
                previewRecoveryAttempts = 0
            }
            finishShutter()
            if (isDestroyed || isFinishing) return@runOnUiThread
            if (requested200) {
                disable200("未能取得 200 MP 照片，已退出该模式")
                resumeCameraSession(rebind = true)
            } else if (isAppResumed && isCameraViewVisible()) {
                if (storageError) showError(MoonI18n.tr(this, "保存失败"), "无法写入本次拍摄，请检查手机剩余存储后重试。")
                else {
                    refreshCameraSettingLabels()
                    resumeCameraSession(rebind = true)
                    showError(MoonI18n.tr(this, "拍摄失败"), "已切换到兼容拍摄模式。取景恢复后，请再按一次快门。")
                }
            }
        }
    }

    private fun verify200(file: File): Boolean =
        ImageUtils.readOriginalInfo(file)?.let { UltraResolution.is200(it.width, it.height) } == true

    @androidx.annotation.RequiresApi(31)
    private fun startMaxPixelCapture(
        capability: UltraCaptureSupport, file: File, look: PhotoLook, quality: PhotoQuality, recipe: GradeRecipe,
        handoffPreset: GradePreset?, stillTargetRotation: Int, shutterTappedAt: Long
    ) {
        stopCameraSession()
        val requestedDegrees = UltraResolution.jpegRotation(capability.sensorRotation, stillTargetRotation)
        val uprightDegrees = UltraResolution.jpegRotation(capability.sensorRotation, Surface.ROTATION_0)
        var exposureNotified = false
        fun reportExposure() {
            if (!exposureNotified) {
                exposureNotified = true
                showExposureFeedback()
            }
        }
        val shot = MaxPixelShot(applicationContext, capability, stillTargetRotation, file,
            onExposureStarted = {
                logShutterTiming("exposure_start", shutterTappedAt, "max_pixel")
                runOnUiThread { reportExposure() }
            }
        ) { success ->
            logShutterTiming(if (success) "staged_jpeg" else "failed", shutterTappedAt, "max_pixel")
            runOnUiThread {
                maxPixelShot = null
                if (isDestroyed) { file.delete(); return@runOnUiThread }
                if (!success) {
                    finishShutter()
                    disable200("系统未能完成 200 MP 拍摄，已退出该模式")
                    resumeCameraSession()
                } else {
                    reportExposure()
                    showCapturedShutterFeedback()
                    cameraExecutor.execute {
                      try {
                        ImageUtils.correctLandscapeCaptureOrientation(file, stillTargetRotation, requestedDegrees, uprightDegrees)
                        val belowTarget = !verify200(file)
                        if (belowTarget) runOnUiThread { disable200("这张未达到 200 MP：已按实际尺寸保存原片") }
                        prepareCapturedPhoto(file, look, quality, null, recipe, handoffPreset = handoffPreset)
                        runOnUiThread { resumeCameraSession() }
                      } catch (error: Throwable) {
                        MoonCaptureTrace.log(this@MainActivity, "maxpixel-save-failed",
                            error.javaClass.simpleName)
                        runOnUiThread {
                            finishShutter()
                            if (!isDestroyed) showError(MoonI18n.tr(this, "保存失败"),
                                "这张照片未能保存，未提交冲洗、不扣点。请再拍一次。")
                            resumeCameraSession()
                        }
                      }
                    }
                }
            }
        }
        maxPixelShot = shot
        // Allow the previous CameraX device to close before acquiring the public Camera2 session.
        binding.root.postDelayed({ if (maxPixelShot === shot && isAppResumed) shot.start() else shot.cancel() }, 220L)
    }

    private fun prepareCapturedPhoto(source: File, look: PhotoLook, quality: PhotoQuality, provider: ImageProvider?, recipe: GradeRecipe,
        localFilm: LocalFilmRecipe? = null,
        localFilmStrength: Int = 70, handoffPreset: GradePreset? = null,
        authorizedRevision: String? = null, skipAiReason: String? = null, presetId: String? = null,
        instantPrint: Boolean = false, dateImprint: String? = null, outputLongEdge: Int? = null
    ): Uri? {
        val prepareStarted = SystemClock.elapsedRealtime()
        MoonCaptureTrace.log(this, "prepare-start",
            "bytes=" + source.length() + " provider=" + (provider != null))
        // AI 直出不保留原图：只在确实要送冲洗时才不进相册；
        // 文件改 direct_ 前缀，孤儿清理直接删除，不会被原片恢复捞回。
        val discardOriginal = provider != null && !MoonSaveOptions.keepDirectOriginal(this)
        val captureSource = if (!discardOriginal) source else {
            val renamed = File(source.parentFile, "direct_" + source.name.removePrefix("capture_"))
            if (source.renameTo(renamed)) renamed else source
        }
        val originalInfo = ImageUtils.readOriginalInfo(captureSource)
        // Otto principle: the original must be safely on disk BEFORE any
        // develop job is submitted. Verify the saved row is readable;
        // on failure abort develop entirely (no points charged) and say so.
        val originalUri: Uri? = try {
            check(originalInfo != null && captureSource.isFile && captureSource.length() > 0) {
                "Captured photo data is unreadable"
            }
            if (discardOriginal) null else {
                val savedUri = saveOriginalCopy(captureSource)
                check(verifySavedOriginal(savedUri)) { "Saved original could not be read back" }
                savedUri
            }
        } catch (error: Exception) {
            Log.e(CAMERA_LOG_TAG, "Saving original to gallery failed", error)
            runCatching { MoonErrorLog.record(this, "save-original",
                "${error.javaClass.simpleName}: ${error.message}") }
            val kept = retainOriginal(captureSource)
            runOnUiThread {
                finishShutter()
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (kept != null) {
                    AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "已拍到，暂未保存到相册"))
                        .setMessage(MoonI18n.tr(this, "原片还没保存到相册，已留在 Moon 里。未提交冲洗、不扣点。腾出空间后可重试保存，无需重拍。\n\n原因：") +
                            error.javaClass.simpleName + ": " + error.message)
                        .setPositiveButton(MoonI18n.tr(this, "重试保存")) { _, _ -> retryRecoveredOriginals() }
                        .setNegativeButton(MoonI18n.tr(this, "稍后"), null).show()
                } else showError(MoonI18n.tr(this, "保存失败"), MoonI18n.tr(this, "本次照片未能保存，未提交冲洗、不扣点。请确认存储空间后再拍摄。\n\n原因：") +
                    error.javaClass.simpleName + ": " + error.message)
            }
            MoonCaptureTrace.log(this, "prepare-save-failed",
                "ms=" + (SystemClock.elapsedRealtime() - prepareStarted))
            return null
        }
        MoonCaptureTrace.log(this, "prepare-saved",
            "ms=" + (SystemClock.elapsedRealtime() - prepareStarted) +
                " discard=" + discardOriginal)
        // 自定义文件夹授权失效时 GallerySaver 会改存 Moon 相册保住照片，
        // 但不能让用户以为存进了自己选的文件夹。
        val savedElsewhere = originalUri?.let { uri ->
            MoonPhotoDestination.choice(this) == MoonPhotoDestination.Choice.CUSTOM &&
                MoonPhotoDestination.activeGrantMissing(this)
        } == true
        val printBitmap = if (instantPrint) runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(captureSource)) { decoder, info, _ ->
                val (width, height) = OriginalCaptureProfile.previewDimensions(info.size.width, info.size.height, 512)
                decoder.setTargetSize(width, height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() else null
        val preview = if (provider != null && recipe == GradeRecipe.MONO) {
            runCatching { ImageUtils.createMonochromePreview(captureSource) }.getOrDefault(captureSource)
        } else captureSource
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                if (discardOriginal) {
                    // 界面已退出、冲洗没启动：原图存回相册，不凭空消失。
                    cameraExecutor.execute {
                        runCatching { saveOriginalCopy(captureSource) }
                        deleteTemporaryCaptureFiles(captureSource, preview)
                    }
                } else deleteTemporaryCaptureFiles(captureSource, preview)
                return@runOnUiThread
            }
            lastOriginalInfo = originalInfo
            if (instantPrint && retroChrome && retroBody==RetroCameraBody.INSTANT) retroShell.savedPhoto(printBitmap)
            finishShutter()
            if (savedElsewhere) showMoonNotice(
                "自定义文件夹授权已失效，原片已改存 Moon 相册，请在设置里重新授权", Toast.LENGTH_LONG)
            if (provider != null && authorizedRevision != null &&
                enqueueEnhancement(captureSource, preview, look, quality, provider, recipe, originalGalleryUri = originalUri, discardOriginal = discardOriginal,
                    expectedConfigRevision = authorizedRevision, presetId = presetId, outputLongEdge = outputLongEdge)) {
                showPendingThumbnail(preview)
                loadPhotoLibrary()
            } else if (discardOriginal) {
                // 冲洗没启动（配置变更/额度等）：原图存回相册并如实提示。
                cameraExecutor.execute {
                    val saved = runCatching { saveOriginalCopy(captureSource) }.getOrNull()
                    deleteTemporaryCaptureFiles(captureSource, preview)
                    runOnUiThread {
                        if (!isDestroyed) {
                            loadPhotoLibrary(preferredUri = saved)
                            showMoonNotice(
                                if (saved != null) "冲洗未启动，原图已保存到相册" else "冲洗未启动，原图未能保存",
                                Toast.LENGTH_LONG)
                        }
                    }
                }
            } else {
                deleteTemporaryCaptureFiles(captureSource, preview)
                loadPhotoLibrary(preferredUri = originalUri)
                previews.show(binding.latestThumbnail, checkNotNull(originalUri), 180, true)
                binding.latestThumbnail.visibility = View.VISIBLE
                binding.importIcon.visibility = View.GONE
                if (localFilm != null) enqueueLocalFilm(checkNotNull(originalUri), localFilm, localFilmStrength, dateImprint)
                val reason = skipAiReason ?: if (provider != null) "未满足发送条件" else null
                if (reason != null) showMoonNotice(MoonI18n.tr(this, "原片已保存，未发送冲洗：$reason"), Toast.LENGTH_LONG)
            }
        }
        return originalUri
    }

    private fun originalName(file: File) = "MOONCAM_ORIGINAL_" + file.nameWithoutExtension.removePrefix("capture_") + ".jpg"

    private fun saveOriginalCopy(file: File): Uri {
        val name = originalName(file)
        if (activeCompatLevel >= MoonCaptureCompat.LEVEL_MINIMAL) {
            // Minimal pipeline: app directory first (never blocks on the
            // OEM MediaProvider), album copy asynchronously afterwards.
            val appUri = GallerySaver.saveToAppDirPublic(this, file, name)
            // Async album copy must read the app-dir copy, not the temp
            // capture file: the caller deletes the temp file as soon as
            // prepare returns, which raced this thread and lost every
            // album copy on MINIMAL devices (FileNotFoundException).
            val appFile = File(appUri.path ?: file.absolutePath)
            Thread({
                runCatching {
                    GallerySaver.saveFileResilient(this, appFile, name)
                    MoonCaptureTrace.log(this, "album-copy-async", "ok=true")
                }.onFailure {
                    MoonCaptureTrace.log(this, "album-copy-async",
                        "ok=false " + it.javaClass.simpleName)
                }
            }, "moon-album-copy").start()
            return appUri
        }
        GallerySaver.findCompleted(this, name)?.let { return it }
        val (uri, fallbackNote) = GallerySaver.saveFileResilient(this, file, name)
        if (fallbackNote != null) runOnUiThread {
            if (!isDestroyed && !isFinishing) showMoonNotice(fallbackNote!!, Toast.LENGTH_LONG)
        }
        return uri
    }

    /** Read-back check: a saved original only counts if it decodes as an image. */
    private fun verifySavedOriginal(uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            val saved = File(uri.path ?: return@runCatching false)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(saved.absolutePath, bounds)
            return@runCatching saved.length() > 0 && bounds.outWidth > 0 && bounds.outHeight > 0
        }
        val size = contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
        if (size <= 0) return@runCatching false
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, bounds)
        }
        bounds.outWidth > 0 && bounds.outHeight > 0
    }.getOrDefault(false)

    private fun recoveryDirectory() = File(filesDir, "original_recovery")
    private val recoveryFallback = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun retainOriginal(source: File): File? {
        val info = ImageUtils.readOriginalInfo(source) ?: return null
        if (info.width <= 0 || info.height <= 0) return null
        val directory = recoveryDirectory()
        val target = File(directory, source.name)
        if ((directory.isDirectory || directory.mkdirs()) && source.renameTo(target)) return target
        // If space is too tight even to create a directory, keep the already captured JPEG in place.
        return source.takeIf { it.isFile }?.also { recoveryFallback.add(it.absolutePath) }
    }

    private var recoverySaving = false
    private var recoveryOffered = false
    private fun retryRecoveredOriginals() {
        if (isDestroyed) return
        if (recoverySaving || shutterGate.busy) {
            showMoonNotice(MoonI18n.tr(this, "正在处理照片，稍后再重试保存"), Toast.LENGTH_SHORT)
            return
        }
        recoverySaving = true
        val task = Runnable {
            val files = (recoveryDirectory().listFiles().orEmpty().toList() + recoveryFallback.map(::File))
                .filter { it.isFile }.distinctBy { it.name }
            var count = 0
            files.forEach { file ->
                // 读回校验通过才删恢复副本，空/坏行不算已保存。
                val saved = runCatching {
                    val uri = saveOriginalCopy(file)
                    check(verifySavedOriginal(uri)) { "Saved original could not be read back" }
                }.isSuccess
                if (saved) {
                    if (file.delete()) recoveryFallback.remove(file.absolutePath)
                    count++
                }
            }
            runOnUiThread {
                recoverySaving = false
                if (!isDestroyed && !isFinishing) {
                    if (count > 0) loadPhotoLibrary()
                    showMoonNotice(MoonI18n.tr(this, "已保存 $count 张，仍待保存 ${files.size - count} 张"), Toast.LENGTH_LONG)
                }
            }
        }
        runCatching { cameraExecutor.execute(task) }.onFailure {
            Thread(task, "moon-recovery-save").start()
        }
    }

    private fun enqueueEnhancement(
        source: File,
        preview: File,
        look: PhotoLook,
        quality: PhotoQuality,
        provider: ImageProvider,
        recipe: GradeRecipe,
        originalGalleryUri: Uri? = null,
        useCaptureTimeContext: Boolean = true,
        schedule: Boolean = true,
        executionPrompt: String? = null,
        expectedConfigRevision: String,
        inputUri: Uri? = null,
        presetId: String? = null,
        textEdit: Boolean = false,
        outputLongEdge: Int? = null,
        discardOriginal: Boolean = false,
        overwriteUri: Uri? = null,
        forceFastTier: Boolean = false
    ): Boolean {
        if (MoonCloud.enabled(this)) {
            return enqueueCloudEnhancement(source, preview, look, quality, provider, recipe,
                originalGalleryUri, useCaptureTimeContext, schedule, executionPrompt, inputUri,
                presetId, textEdit, outputLongEdge, discardOriginal, overwriteUri, forceFastTier)
        }
        val ticket = runCatching { imageProfiles.ticketForActive() }.getOrNull()
        if (ticket == null || ticket.provider != provider || ticket.version != expectedConfigRevision ||
            runCatching { imageProfiles.claim(ticket) }.getOrNull() == null) {
            showMoonNotice(MoonI18n.tr(this, "服务配置变更或不可用，未发送照片"), Toast.LENGTH_LONG)
            return false
        }
        val routedQuality = quality.takeIf { provider.editModel(it) == ticket.model }
            ?: PhotoQuality.entries.firstOrNull { provider.editModel(it) == ticket.model } ?: return false
        val reservation = budgetStore.tryReserve(routedQuality, provider) ?: run {
            showBudgetLimitReached()
            return false
        }
        val jobId = UUID.randomUUID().toString()
        val job = PendingGeneration(
            id = jobId,
            sourcePath = source.absolutePath,
            previewPath = preview.absolutePath,
            look = look,
            quality = routedQuality,
            createdAt = System.currentTimeMillis(),
            captureZoneId = ZoneId.systemDefault().id,
            status = GenerationStatus.QUEUED,
            reservation = reservation,
            provider = provider,
            recipe = recipe,
            originalGalleryUri = originalGalleryUri?.toString(),
            useCaptureTimeContext = useCaptureTimeContext,
            configRevision = expectedConfigRevision,
            executionPrompt = executionPrompt,
            inputUri = inputUri?.toString(),
            presetId = presetId,
            textEdit = textEdit,
            outputLongEdge = outputLongEdge,
            discardOriginal = discardOriginal,
            overwriteUri = overwriteUri?.toString()
        )
        if (!generationStore.add(job.bindApiRoute(ticket))) {
            budgetStore.release(job, status = "queue_write_failed")
            showMoonNotice(MoonI18n.tr(this, "未能保存冲洗任务，照片未发送。请重试。"), Toast.LENGTH_LONG)
            return false
        }
        refreshPendingGenerations()
        if (!schedule) return true
        return try {
            GenerationWorkScheduler.enqueue(this)
            updateBudgetIndicator()
            updateProcessingIndicators()
            true
        } catch (error: Exception) {
            // A running worker can claim the durable entry before this enqueue call returns.
            // Never release its reservation or ask the caller to discard its staged photo.
            val removed = generationStore.removeIfStatus(job.id, GenerationStatus.QUEUED)
            if (removed != null) budgetStore.release(removed, status = "enqueue_failed")
            refreshPendingGenerations()
            showMoonNotice(if (removed != null) "无法启动后台冲洗" else "冲洗任务已保留，可在队列查看进度", Toast.LENGTH_LONG)
            removed == null
        }
    }

    /** Official cloud mode enqueue: no API ticket, no USD budget; points are charged server-side. */
    private fun enqueueCloudEnhancement(
        source: File, preview: File, look: PhotoLook, quality: PhotoQuality,
        provider: ImageProvider, recipe: GradeRecipe, originalGalleryUri: Uri?,
        useCaptureTimeContext: Boolean, schedule: Boolean, executionPrompt: String?,
        inputUri: Uri?, presetId: String?, textEdit: Boolean, outputLongEdge: Int?,
        discardOriginal: Boolean = false, overwriteUri: Uri? = null, forceFastTier: Boolean = false
    ): Boolean {
        // 画面修复固定快速档 1 点，不改用户原有档位选择。
        val model = if (forceFastTier) MoonCloud.MODELS[0] else MoonCloud.model(this)
        val job = PendingGeneration(
            id = UUID.randomUUID().toString(),
            sourcePath = source.absolutePath,
            previewPath = preview.absolutePath,
            look = look,
            quality = quality,
            createdAt = System.currentTimeMillis(),
            captureZoneId = ZoneId.systemDefault().id,
            status = GenerationStatus.QUEUED,
            reservation = BudgetReservation(
                monthKey = java.time.YearMonth.now().toString(),
                amountUsd = 0.0,
                qualityKey = quality.name
            ),
            provider = provider,
            recipe = recipe,
            originalGalleryUri = originalGalleryUri?.toString(),
            useCaptureTimeContext = useCaptureTimeContext,
            executionPrompt = executionPrompt,
            inputUri = inputUri?.toString(),
            presetId = presetId,
            textEdit = textEdit,
            outputLongEdge = outputLongEdge,
            discardOriginal = discardOriginal,
            overwriteUri = overwriteUri?.toString(),
            cloudModel = model.id,
            cloudResolution = if (forceFastTier) "1K" else MoonCloud.resolution(this)
        )
        if (!generationStore.add(job)) {
            showMoonNotice(MoonI18n.tr(this, "未能保存冲洗任务，照片未发送。请重试。"), Toast.LENGTH_LONG)
            return false
        }
        refreshPendingGenerations()
        if (!schedule) return true
        return try {
            GenerationWorkScheduler.enqueue(this)
            updateProcessingIndicators()
            true
        } catch (error: Exception) {
            val removed = generationStore.removeIfStatus(job.id, GenerationStatus.QUEUED)
            refreshPendingGenerations()
            showMoonNotice(if (removed != null) "无法启动后台冲洗" else "冲洗任务已保留，可在队列查看进度", Toast.LENGTH_LONG)
            removed == null
        }
    }

    private fun showPendingThumbnail(file: File) {
        val fromHidden = binding.latestThumbnail.visibility != View.VISIBLE
        previews.show(binding.latestThumbnail, Uri.fromFile(file), 180, true)
        binding.latestThumbnail.visibility = View.VISIBLE
        binding.importIcon.visibility = View.GONE
        updateProcessingIndicators()
        animateThumbnail(fromHidden = fromHidden)
    }

    private fun logShutterTiming(phase: String, tappedAt: Long, mode: String) {
        Log.i(CAMERA_LOG_TAG, "MOON_SHUTTER phase=$phase mode=$mode elapsedMs=${SystemClock.elapsedRealtime() - tappedAt}")
    }

    private fun showExposureFeedback() {
        if (!isDestroyed && usesCameraSounds() && (isAppResumed || MoonCameraSounds.required())) {
            cameraSounds?.photo(retroBody.takeIf { retroChrome }, retroSoundsEnabled())
        }
        if (isAppResumed && !isFinishing && !isDestroyed && isCameraViewVisible()) showCaptureFlash()
    }

    private fun showCapturedShutterFeedback() {
        if (!isAppResumed || isFinishing || isDestroyed || !isCameraViewVisible()) return
        playHaptic(HapticCue.SHUTTER, binding.shutterButton)
        if (isFoldLayout) binding.foldProcessingStatus.setText(R.string.moon_shot_acquired)
    }

    // Touch feedback never substitutes a live preview frame for the picture or delays submission with a GPU read.
    private fun showShutterPress() {
        if (!motionEnabled()) return
        binding.shutterButton.animate().cancel()
        binding.shutterButton.animate()
            .scaleX(0.86f)
            .scaleY(0.86f)
            .setDuration(65L)
            .withEndAction {
                binding.shutterButton.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(115L)
                    .start()
            }
            .start()

    }

    private fun deleteTemporaryCaptureFiles(source: File, preview: File) {
        source.delete()
        if (preview != source) preview.delete()
    }

    private fun animateThumbnail(fromHidden: Boolean) {
        binding.latestThumbnail.apply {
            animate().cancel()
            if (!isAppResumed) {
                alpha = 1f
                scaleX = 1f
                scaleY = 1f
                return
            }
            if (fromHidden) {
                alpha = 0f
                scaleX = 0.82f
                scaleY = 0.82f
            } else {
                alpha = 1f
                scaleX = 0.94f
                scaleY = 0.94f
            }
            animate()
                .alpha(1f)
                .scaleX(1.04f)
                .scaleY(1.04f)
                .setDuration(170)
                .withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                }
                .start()
        }
    }

    private fun viewerItems(): List<ViewerItem> =
        pendingGenerations.sortedByDescending { it.createdAt }.map(ViewerItem::Pending) +
            appPhotos.map(ViewerItem::Saved)

    private fun rollGroups(): List<RollGroup<ViewerItem>> = cachedRollGroups ?: groupRoll(viewerItems().map { item ->
        when (item) {
            is ViewerItem.Pending -> RollEntry(
                item, item.stableId, item.generation.originalGalleryUri, item.generation.createdAt, RollEntry.Role.PENDING
            )
            is ViewerItem.Saved -> {
                val key = item.photo.uri.toString()
                val source = sourceLinks[key]
                val role = when {
                    PhotoKind.of(item.photo.displayName) == PhotoKind.LOCAL -> RollEntry.Role.LOCAL
                    source != null -> RollEntry.Role.RESULT
                    PhotoKind.of(item.photo.displayName) == PhotoKind.ORIGINAL -> RollEntry.Role.ORIGINAL
                    PhotoKind.of(item.photo.displayName) == PhotoKind.GENERATED -> RollEntry.Role.RESULT
                    else -> RollEntry.Role.UNKNOWN
                }
                val time = resultDetails[key]?.finishedAt ?: (item.photo.dateAddedSeconds * 1_000L)
                RollEntry(item, key, source, time, role)
            }
        }
    }).map { group ->
        group.copy(entries = stableVersions.assign(group.id, group.entries))
    }.also { cachedRollGroups = it }

    private val stableVersions by lazy { StableVersionStore(this) }

    private fun activeRollGroup(): RollGroup<ViewerItem>? =
        rollGroups().firstOrNull { group -> group.entries.any { it.value.stableId == viewingId } }

    private fun rollFacet(entry: RollEntry<ViewerItem>): RollFacet? {
        val result = resultDetails[entry.key] ?: return null
        val title = result.title.takeIf { it.isNotBlank() }
        return RollFacet(result.category ?: knownRecipeCategories[title], title)
    }

    private fun visibleRollGroups(): List<RollGroup<ViewerItem>> {
        val groups = rollGroups()
        if (rollFilter.kind == RollFilter.Kind.ALL) return groups
        val snapshot = cachedProjection
        if (snapshot?.first == rollFilter) return snapshot.second
        return groups.mapNotNull { rollFilter.project(it, ::rollFacet) }.also { cachedProjection = rollFilter to it }
    }

    private fun applyRollFilter(filter: RollFilter) {
        if (filter.kind != RollFilter.Kind.LOCAL) pendingSavedCopyFocus = null
        val leavingAlternate = timelineMedia != null
        if (leavingAlternate) setTimelineMedia(null)
        if (rollFilter == filter && !leavingAlternate) { renderTimelineFilterChips(); return }
        val reset = rollFilter != filter
        rollFilter = filter
        rollSelecting = false
        selectedSources.clear()
        exitAlbumSelecting(refresh = false)
        if (reset) timelineLimit = TILE_PAGE_SIZE
        renderRollTimeline(reset = reset)
    }

    private fun currentViewerItem(): ViewerItem? = viewingId?.let { id -> viewerItems().firstOrNull { it.stableId == id } }

    private fun refreshPendingGenerations() {
        val next = generationStore.list()
        if (pendingGenerations == next) return
        pendingGenerations.clear()
        pendingGenerations += next
        cachedRollGroups = null
        cachedProjection = null
    }

    private fun refreshGenerationState(completedUri: Uri? = null, reloadPhotos: Boolean = false) {
        val refreshStartedAt = SystemClock.elapsedRealtime()
        val visibleId = currentViewerItem()?.stableId
        refreshPendingGenerations()
        updateBudgetIndicator()
        updateLibraryThumbnail()
        if (reloadPhotos || completedUri != null) loadPhotoLibrary(completedUri, visibleId)
        else if (binding.rollTimelineOverlay.visibility == View.VISIBLE && rollItems != viewerItems()) renderRollTimeline()
        if (!reloadPhotos && binding.resultOverlay.visibility == View.VISIBLE && visibleId != null) {
            val rows = viewerItems()
            val index = rows.indexOfFirst { it.stableId == visibleId }
            if (index >= 0) {
                currentPhotoIndex = index
                refreshViewerPresentation(rows[index])
            } else closePhotoViewer()
        }
        updateProcessingIndicators()
        Log.i("MoonPerf", "generation state refresh ${SystemClock.elapsedRealtime() - refreshStartedAt}ms")
    }

    private fun cleanupOrphanPendingFiles() {
        recoveryDirectory().mkdirs()
        val tracked = generationStore.list().flatMap { job ->
            listOfNotNull(job.sourcePath, job.previewPath, job.resultPath)
        }.toSet()
        File(filesDir, "pending").listFiles()?.forEach { file ->
            if (file.absolutePath !in tracked) {
                if ((file.name.startsWith("capture_") || file.name.startsWith("direct_")) &&
                    ImageUtils.readOriginalInfo(file) != null) {
                    if (runCatching { GallerySaver.findCompleted(this, originalName(file)) }.getOrNull() != null) file.delete()
                    else retainOriginal(file)
                } else file.delete()
            }
        }
    }

    private fun loadPhotoLibrary(preferredUri: Uri? = null, visibleIdOverride: String? = null) {
        val visibleId = visibleIdOverride ?: currentViewerItem()?.stableId
        val requestPhoto = displayedPhotoUri
        val request = ++libraryRequest
        galleryExecutor.execute {
            val loaded = runCatching { GallerySaver.listEditedPhotos(this) }.getOrNull()
            if (loaded == null) {
                runOnUiThread { if (!isDestroyed) blockNotice("相册读取失败，显示的可能不是最新照片") }
                return@execute
            }
            val links = importLinkStore.snapshot()
            val details = importLinkStore.resultDetails()
            runOnUiThread {
                if (request != libraryRequest || isDestroyed) return@runOnUiThread
                val activeId = viewingId
                refreshPendingGenerations()
                val changed = appPhotos != loaded || sourceLinks != links || resultDetails != details
                sourceLinks = links
                resultDetails = details
                if (changed) {
                    cachedRollGroups = null
                    cachedProjection = null
                    appPhotos.clear()
                    appPhotos.addAll(loaded)
                }
                updateLibraryThumbnail()
                if (binding.resultOverlay.visibility == View.VISIBLE) {
                    val items = viewerItems()
                    if (items.isEmpty()) {
                        returnToCamera()
                    } else {
                        val preferred = preferredUri.takeIf { visibleId == activeId && requestPhoto == displayedPhotoUri }
                        val target = preferred?.let { uri ->
                            items.indexOfFirst {
                                it is ViewerItem.Saved && it.photo.uri == uri
                            }.takeIf { it >= 0 }
                        } ?: activeId?.let { id ->
                            items.indexOfFirst { it.stableId == id }.takeIf { it >= 0 }
                        }
                        if (target == null) closePhotoViewer()
                        else if (preferred != null || items[target].stableId != activeId) showPhotoAt(target)
                        else {
                            currentPhotoIndex = target
                            refreshViewerPresentation(items[target])
                        }
                    }
                }
                if (binding.rollTimelineOverlay.visibility == View.VISIBLE &&
                    (changed || rollItems != viewerItems())) renderRollTimeline()
                val savedCopyFocus = pendingSavedCopyFocus
                if (savedCopyFocus != null && timelineMedia == null &&
                    rollFilter.kind == RollFilter.Kind.LOCAL && binding.rollTimelineOverlay.visibility == View.VISIBLE &&
                    binding.importEditorOverlay.visibility != View.VISIBLE && !settingsOpen) {
                    viewerItems().asSequence().filterIsInstance<ViewerItem.Saved>()
                        .firstOrNull { it.photo.uri == savedCopyFocus }?.let {
                            pendingSavedCopyFocus = null
                            openTimelineItem(it.stableId)
                        }
                }
                if (binding.rollTimelineOverlay.visibility == View.VISIBLE && timelineMedia == null &&
                    binding.importEditorOverlay.visibility != View.VISIBLE && !settingsOpen) {
                    restoreTimelineAnchor?.let { anchor ->
                        restoreTimelineAnchor = null
                        timelineRecycler.restoreAnchor(anchor)
                    }
                    restoreViewerId?.let { exact ->
                        restoreViewerId = null
                        val savedDraft = restoreFilmDraft
                        restoreFilmDraft = null
                        val index = viewerItems().indexOfFirst { it.stableId == exact }
                        if (index >= 0) {
                            val savedAnchor = returnAlbumAnchor
                            openTimelineItem(exact)
                            returnAlbumAnchor = savedAnchor
                            viewerOpenedFromTimeline = restoreViewerFromAlbum
                            if (savedDraft != null) applyViewerLocalFilm(savedDraft)
                        } else showMoonNotice(MoonI18n.tr(this, "上次看的照片已不可读"), Toast.LENGTH_SHORT)
                    }
                }
                if (preferredUri != null) animateThumbnail(fromHidden = false)
                updateProcessingIndicators()
            }
        }
    }

    private fun updateLibraryThumbnail() {
        val pending = pendingGenerations.maxByOrNull { it.createdAt }
        val latest = appPhotos.firstOrNull { PhotoKind.of(it.displayName) == PhotoKind.ORIGINAL } ?: appPhotos.firstOrNull()
        when {
            latest != null -> previews.show(binding.latestThumbnail, latest.uri, 180, true)
            pending != null -> previews.show(binding.latestThumbnail, Uri.fromFile(File(pending.previewPath)), 180, true)
            else -> previews.clear(binding.latestThumbnail)
        }
        val hasContent = pending != null || latest != null
        binding.latestThumbnail.visibility = if (hasContent) View.VISIBLE else View.GONE
        binding.importIcon.visibility = if (hasContent) View.GONE else View.VISIBLE
        updateFoldPreviewPanel()
    }

    private fun updateFoldPreviewPanel() {
        if (!isFoldLayout) {
            binding.foldProcessingAnimation.stop()
            binding.foldGenerationEffect.stop()
            return
        }
        val pending = pendingGenerations.maxByOrNull { it.createdAt }
        val latest = appPhotos.firstOrNull()
        when {
            pending != null -> {
                previews.show(binding.foldPreviewImage, Uri.fromFile(File(pending.previewPath)), 720, true)
                val isPaused = pending.status == GenerationStatus.PAUSED
                binding.foldProcessingStatus.setText(
                    if (isPaused) R.string.moon_processing_paused else R.string.moon_processing
                )
                if (isAppResumed && !isPaused) {
                    binding.foldProcessingAnimation.start()
                    binding.foldGenerationEffect.start()
                } else {
                    binding.foldProcessingAnimation.stop()
                    binding.foldGenerationEffect.stop()
                }
            }
            latest != null -> {
                previews.show(binding.foldPreviewImage, latest.uri, 720, true)
                binding.foldProcessingStatus.setText(R.string.moon_last_shot)
                binding.foldProcessingAnimation.stop()
                binding.foldGenerationEffect.stop()
            }
            else -> {
                previews.clear(binding.foldPreviewImage)
                binding.foldProcessingStatus.setText(R.string.moon_ready)
                binding.foldProcessingAnimation.stop()
                binding.foldGenerationEffect.stop()
            }
        }
    }

    private fun openPhotoLibrary() {
        val t0 = android.os.SystemClock.elapsedRealtime()
        if (recording != null) return
        setDrawer(false)
        if (deferCameraExit(::openPhotoLibrary)) return
        stopCameraSession()
        binding.frontCameraButton.visibility = View.GONE
        binding.rollTimelineOverlay.visibility = View.VISIBLE
        syncScreenOrientation()
        binding.rollTimelineOverlay.bringToFront()
        // 界面先行：时间线渲染与恢复目录扫描延后一帧/后台，点击立即有反馈。
        binding.rollTimelineOverlay.post {
            if (isDestroyed || isFinishing) return@post
            renderRollTimeline()
            android.util.Log.i("MoonPerf", "album open ${android.os.SystemClock.elapsedRealtime() - t0}ms")
        }
        if (!recoveryOffered) {
            recoveryOffered = true
            galleryExecutor.execute {
                val has = recoveryDirectory().list()?.isNotEmpty() == true || recoveryFallback.isNotEmpty()
                if (has) runOnUiThread {
                    if (!isDestroyed && !isFinishing) AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "有原片还没保存"))
                        .setMessage(MoonI18n.tr(this, "这些原片还在 Moon。可以重试保存到相册，不会重新拍摄或上传。"))
                        .setPositiveButton(MoonI18n.tr(this, "重试保存")) { _, _ -> retryRecoveredOriginals() }
                        .setNegativeButton(MoonI18n.tr(this, "稍后"), null).show()
                }
            }
        }
        requestLegacyRollAccessIfNeeded()
        updateRotationSensorRegistration()
        updateProcessingIndicators()
    }

    @Suppress("DEPRECATION")
    private fun requestLegacyRollAccessIfNeeded() {
        // Public build: the predecessor-app roll check from private builds is removed.
        // Device-gallery permission is requested explicitly from openDeviceGallery().
    }

    private fun deviceGalleryPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun devicePhotoAccess(): DevicePhotoAccess {
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        val permissions = deviceGalleryPermissions()
        return classifyDevicePhotoAccess(granted(permissions[0]), permissions.getOrNull(1)?.let(::granted) == true)
    }

    private fun openDeviceGallery() {
        showDeviceGallery()
        if (devicePhotoAccess() == DevicePhotoAccess.NONE) deviceGalleryPermissionLauncher.launch(deviceGalleryPermissions())
    }

    private fun canBrowseDeviceVideos(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return devicePhotoAccess() == DevicePhotoAccess.FULL
        // No full video-library permission: on Android 14+ only user-selected (partial) videos are browsable.
        return Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(this,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestDeviceVideoAccess() {
        val permissions = when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            else -> deviceGalleryPermissions()
        }
        deviceVideoPermissionLauncher.launch(permissions)
    }

    private fun showDeviceGallery() {
        val access = devicePhotoAccess()
        if (deviceGalleryAccessOnLoad != null && deviceGalleryAccessOnLoad != access) deviceGalleryAnchor = null
        deviceGalleryAccessOnLoad = access
        deviceGalleryVideosOnLoad = canBrowseDeviceVideos()
        setTimelineMedia("device")
        renderTimelineFilterChips()
        deviceGalleryExitSelection = showMoonDeviceGallery(binding.timelineAlternate, previews, galleryExecutor, access,
            restore = deviceGalleryAnchor, onAnchorChanged = { deviceGalleryAnchor = it },
            onManageAccess = {
                if (devicePhotoAccess() == DevicePhotoAccess.FULL ||
                    devicePhotoAccess() == DevicePhotoAccess.NONE &&
                    !deviceGalleryPermissions().any(::shouldShowRequestPermissionRationale)) {
                    // Also works when "don't ask again" is active. The automatic entry path
                    // already offered the OS prompt; this button is explicitly for Settings.
                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)))
                } else deviceGalleryPermissionLauncher.launch(deviceGalleryPermissions())
            },
            onPick = ::choosePhotoToImport, onSelected = ::showImportEditor,
            videoAccess = deviceGalleryVideosOnLoad,
            onVideoSelected = ::showDeviceVideo,
            onManageVideoAccess = ::requestDeviceVideoAccess,
            onPhotoNavigation = { candidates -> devicePhotoNavigation = candidates },
            onDeleteRequest = { uris, done ->
                confirmBatchDelete("删除 ${uris.size} 项媒体？",
                    "照片和视频都会从手机永久删除，不可恢复。", uris, "项") { deleted, failed ->
                    done(deleted, failed); 0 to 0
                }
            })
    }

    private fun choosePhotoToImport() {
        devicePhotoNavigation = emptyList()
        playHaptic(HapticCue.TAP)
        importPhotoLauncher.launch(arrayOf("image/*"))
    }

    private fun showDeviceVideo(uri: Uri) {
        systemVideoDialog?.dismiss()
        val video = android.widget.VideoView(this)
        val player = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(video, FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        }
        val available = binding.timelineAlternate.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        player.minimumHeight = (available * .55f).toInt()
        val dialog = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "本机录像")).setView(player)
            .setPositiveButton(MoonI18n.tr(this, "关闭"),null).showMoonConfirmation(this, forceModern = true)
        systemVideoDialog = dialog
        val controls = android.widget.MediaController(this).apply { setAnchorView(video) }
        video.setMediaController(controls)
        video.setOnPreparedListener { if (systemVideoDialog === dialog) video.start() }
        video.setOnErrorListener { _,_,_ ->
            if (systemVideoDialog === dialog) {
                dialog.dismiss()
                showError(MoonI18n.tr(this, "无法播放"), "请检查这段视频的访问权限或格式。")
            }
            true
        }
        dialog.setOnDismissListener {
            video.stopPlayback()
            if (systemVideoDialog === dialog) systemVideoDialog = null
        }
        video.setVideoURI(uri)
    }

    private fun resetImportPhotoZoom() {
        importPhotoScale = 1f
        binding.importPreviewImage.apply {
            scaleX = 1f; scaleY = 1f
            translationX = 0f; translationY = 0f
        }
    }

    private fun configureImportPhotoGestures() {
        val image = binding.importPreviewImage
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                importPhotoGestureActive = true
                importPhotoScale = (importPhotoScale * detector.scaleFactor).coerceIn(1f,4f)
                image.scaleX = importPhotoScale
                image.scaleY = importPhotoScale
                if (importPhotoScale <= 1.01f) resetImportPhotoZoom()
                return true
            }
        })
        image.setOnTouchListener { _, event ->
            if (importingSource || awaitingImportFilmRestore) return@setOnTouchListener false
            pinch.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    importPhotoGestureActive = false
                    downX = event.x; downY = event.y
                    lastX = event.rawX; lastY = event.rawY
                }
                MotionEvent.ACTION_POINTER_DOWN -> importPhotoGestureActive = true
                MotionEvent.ACTION_MOVE -> {
                    if (!pinch.isInProgress && event.pointerCount == 1 && importPhotoScale > 1.01f) {
                        val maxX = image.width * (importPhotoScale - 1f) / 2f
                        val maxY = image.height * (importPhotoScale - 1f) / 2f
                        image.translationX = (image.translationX + event.rawX - lastX).coerceIn(-maxX,maxX)
                        image.translationY = (image.translationY + event.rawY - lastY).coerceIn(-maxY,maxY)
                    }
                    lastX = event.rawX; lastY = event.rawY
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - downX
                    if (!importPhotoGestureActive && importPhotoScale <= 1.01f &&
                        kotlin.math.abs(dx) > dp(56f) && kotlin.math.abs(dx) > kotlin.math.abs(event.y-downY)*1.4f) {
                        val index = devicePhotoNavigation.indexOf(pendingImportOriginalUri)
                        if (index >= 0) devicePhotoNavigation.getOrNull(index + if (dx < 0f) 1 else -1)?.let(::showImportEditor)
                    } else image.performClick()
                }
            }
            true
        }
    }

    private fun showDevicePhotoDetails() {
        val uri = pendingImportOriginalUri ?: return
        val heading = listOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.DATE_ADDED)
        galleryExecutor.execute {
            val details = runCatching {
                contentResolver.query(uri, heading.toTypedArray(), null, null, null)?.use { row ->
                    if (!row.moveToFirst()) return@use null
                    val width = row.getInt(1)
                    val height = row.getInt(2)
                    val seconds = row.getLong(3)
                    listOfNotNull(row.getString(0), if (width > 0 && height > 0) "$width × $height 像素" else null,
                        if (seconds > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(seconds*1000L)) else null)
                        .joinToString("\n").ifBlank { null }
                }
            }.getOrNull()
            runOnUiThread {
                if (isDestroyed || isFinishing || uri != pendingImportOriginalUri) return@runOnUiThread
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "照片详情")).setMessage(details ?: "系统未提供这张照片的详细资料。")
                    .setPositiveButton(MoonI18n.tr(this, "关闭"),null).showMoonConfirmation(this, forceModern = true)
            }
        }
    }

    private fun showImportEditor(originalUri: Uri) {
        resetImportPhotoZoom()
        pendingSavedCopyFocus = null
        ++importTicket
        importingSource = false
        binding.importDevelopButton.isEnabled = true
        binding.importDevelopButton.text = MoonI18n.tr(this, "AI 冲洗")
        pendingImportOriginalUri = originalUri
        val previewStartedAt = SystemClock.elapsedRealtime()
        // 界面先行（1.5.30）：覆盖层壳先出，预览解码与配方标签刷新后填，
        // 不让 refreshGradeLabels 的相机侧重排挡在选图返回的第一帧前。
        binding.importEditorOverlay.visibility = View.VISIBLE
        syncScreenOrientation()
        binding.importEditorOverlay.bringToFront()
        playHaptic(HapticCue.CONFIRM)
        Log.i("MoonPerf", "import pick shell ${SystemClock.elapsedRealtime() - previewStartedAt}ms")
        previews.show(binding.importPreviewImage, originalUri, 960, false) { loaded ->
            Log.i("MoonPerf", "import preview loaded=$loaded ${SystemClock.elapsedRealtime() - previewStartedAt}ms")
            if (!loaded && pendingImportOriginalUri == originalUri && binding.importEditorOverlay.visibility == View.VISIBLE) {
                showError(MoonI18n.tr(this, "预览不可用"), "无法读取预览，可能是照片尚未下载或格式不受支持。")
            }
        }
        binding.importEditorOverlay.post { if (!isDestroyed) refreshGradeLabels() }
    }

    private fun editDevicePhotoLocally(restore: FilmDialogDraft? = null) {
        val input = pendingImportOriginalUri ?: return
        if (importingSource || awaitingImportFilmRestore || binding.importEditorOverlay.visibility != View.VISIBLE) return
        val ticket = importTicket
        withOverwriteConsent(listOf(input)) { granted ->
            showLocalFilm(input, filmExecutor, restore = restore, onDraftChanged = { activeFilmDraft = it },
                onClosed = { activeFilmDraft = null },
                overwriteUri = input.takeIf { it in granted }) { savedCopy ->
                activeFilmDraft = null
                if (isFinishing || isDestroyed || importTicket != ticket) return@showLocalFilm
                cancelImportEditor()
                setTimelineMedia(null)
                applyRollFilter(RollFilter(RollFilter.Kind.LOCAL))
                pendingSavedCopyFocus = savedCopy
                loadPhotoLibrary()
                showMoonNotice(when {
                    savedCopy == input -> "已覆盖原图"
                    MoonSaveOptions.overwriteOnEdit(this) -> "覆盖未获授权，滤镜副本已另存到 Moon 相册"
                    else -> "滤镜副本已保存到 Moon 相册"
                }, Toast.LENGTH_SHORT)
            }
        }
    }

    private fun enqueueImportedPhoto() {
        val uri = pendingImportOriginalUri ?: return
        if (importingSource) return
        importingSource = true
        val ticket = ++importTicket
        binding.importDevelopButton.isEnabled = false
        binding.importFilmButton.isEnabled = false
        binding.importEditorCloseButton.isEnabled = false
        binding.importFilmButton.alpha = .55f
        binding.importEditorCloseButton.alpha = .55f
        binding.importDevelopButton.text = MoonI18n.tr(this, "正在导入…")
        val importStartedAt = SystemClock.elapsedRealtime()
        // 专用线程：不再排在相册扫描/设备图库的单线程 galleryExecutor 后面。
        importExecutor.execute {
            val saved = runCatching {
                val file = ImageUtils.copyUriToPending(this, uri)
                try {
                    val imported = GallerySaver.saveImportedOriginal(this, file)
                    // 保留这份拷贝供确认冲洗复用（原流程删掉后确认时再全量拷一遍）。
                    pendingImportCopy?.second?.delete()
                    pendingImportCopy = imported to file
                    imported
                } catch (t: Throwable) { file.delete(); throw t }
            }
            Log.i("MoonPerf", "import copy+save ${SystemClock.elapsedRealtime() - importStartedAt}ms ok=${saved.isSuccess}")
            runOnUiThread {
                if (isDestroyed || ticket != importTicket) return@runOnUiThread
                importingSource = false
                binding.importDevelopButton.isEnabled = true
                binding.importFilmButton.isEnabled = true
                binding.importEditorCloseButton.isEnabled = true
                binding.importFilmButton.alpha = 1f
                binding.importEditorCloseButton.alpha = 1f
                binding.importDevelopButton.text = MoonI18n.tr(this, "AI 冲洗")
                saved.onSuccess { imported ->
                    cancelImportEditor()
                    setTimelineMedia(null)
                    // 配方面板先出；相册全量扫描延后，不与面板首帧抢主线程/IO。
                    showAgentPanel(imported, imported, browseAll = true)
                    binding.rollTimelineOverlay.post { if (!isDestroyed) loadPhotoLibrary() }
                }.onFailure {
                    showError(MoonI18n.tr(this, "导入失败"), "无法读取或保存这张照片；手机原图没有改动。")
                }
            }
        }
    }

    private fun cancelImportEditor() {
        if (importingSource) return
        playHaptic(HapticCue.TAP)
        ++importTicket
        importingSource = false
        pendingImportOriginalUri = null
        activeFilmDraft = null
        restoreFilmDraft = null
        awaitingImportFilmRestore = false
        resetImportPhotoZoom()
        previews.clear(binding.importPreviewImage)
        binding.importPreviewImage.colorFilter = null
        binding.importEditorOverlay.visibility = View.GONE
        binding.rollTimelineOverlay.bringToFront()
    }

    private var lastTimelineRenderKey: String? = null
    private fun renderRollTimeline(anchor: MoonTimelineAnchor? = timelineRecycler.saveAnchor(), reset: Boolean = false) {
        val timelineStartedAt = SystemClock.elapsedRealtime()
        val itemsNow = viewerItems()
        // 轮询/状态广播频繁触发时，条目+筛选+分页都没变就不全量重渲染。
        val renderKey = "${itemsNow.size}|${itemsNow.firstOrNull()?.stableId}|${itemsNow.lastOrNull()?.stableId}|" +
            "$rollFilter|$timelineLimit|$timelineMedia|${resultDetails.size}|${sourceLinks.size}|" +
            "${pendingGenerations.size}|${pendingGenerations.firstOrNull()?.id}|${pendingGenerations.firstOrNull()?.status}"
        if (!reset && renderKey == lastTimelineRenderKey &&
            binding.rollTimelineOverlay.visibility == View.VISIBLE) return
        lastTimelineRenderKey = renderKey
        rollItems = itemsNow
        refreshSelectionControls()
        renderTimelineFilterChips()
        binding.timelineSubtitle.visibility = View.GONE
        updateQueueButton()
        val items = visibleRollGroups()
        val count = minOf(timelineLimit, items.size)
        val zone = ZoneId.systemDefault()
        val rows = buildList<MoonTimelineRow> {
            if (count == 0) {
                add(MoonTimelineRow.Action(
                    MoonI18n.tr(this@MainActivity, if (rollFilter.kind == RollFilter.Kind.ALL) "还没有照片" else "这个分类还没有照片"), false))
            } else {
                val groups = items.subList(0, count).groupBy {
                    YearMonth.from(java.time.Instant.ofEpochMilli(it.sortTime).atZone(zone)).toString()
                }.toSortedMap(compareByDescending { it })
                groups.forEach { (key, photos) ->
                    val month = MoonTimelineMonth(key, budgetMonthLabel(key), photos.size)
                    add(MoonTimelineRow.Header(month))
                    photos.asSequence().map(::timelineTile).chunked(3).forEach { add(MoonTimelineRow.Photos(month, it)) }
                }
                if (items.size > count) add(MoonTimelineRow.Action(MoonI18n.tr(this@MainActivity, "加载更多照片"), true))
            }
        }
        timelineRecycler.setRows(rows, if (reset) null else anchor, reset)
        Log.i("MoonPerf", "timeline render rows=${rows.size} ${SystemClock.elapsedRealtime() - timelineStartedAt}ms")
        timelineRecycler.activateImages(timelineMedia == null && isAppResumed)
        binding.timelineScroll.post { updateStickyMonthHeader() }
    }

    private fun loadMoreTimeline() {
        if (timelineMedia != null || binding.rollTimelineOverlay.visibility != View.VISIBLE) return
        val count = visibleRollGroups().size
        if (count <= timelineLimit) return
        timelineLimit = (timelineLimit + TILE_PAGE_SIZE).coerceAtMost(count)
        renderRollTimeline()
    }

    private fun updateStickyMonthHeader() {
        if (timelineMedia != null || binding.rollTimelineOverlay.visibility != View.VISIBLE) {
            binding.stickyMonthHeader.visibility = View.INVISIBLE
            return
        }
        val sticky = timelineRecycler.sticky()
        if (sticky == null) {
            binding.stickyMonthHeader.tag = null
            binding.stickyMonthTitle.text = ""
            binding.stickyMonthSubtitle.text = ""
            binding.stickyMonthHeader.translationY = 0f
            binding.stickyMonthHeader.visibility =
                if (pendingGenerations.isEmpty()) View.INVISIBLE else View.VISIBLE
            return
        }
        if (binding.stickyMonthHeader.tag != sticky.month.key) {
            binding.stickyMonthHeader.tag = sticky.month.key
            binding.stickyMonthTitle.text = sticky.month.title
            binding.stickyMonthTitle.requestLayout()
        }
        val count = resources.getQuantityString(R.plurals.moon_photo_count, sticky.month.count, sticky.month.count)
        if (binding.stickyMonthSubtitle.text != count) binding.stickyMonthSubtitle.text = count
        binding.stickyMonthHeader.visibility = View.VISIBLE
        binding.stickyMonthHeader.translationY =
            ((sticky.nextTop ?: Int.MAX_VALUE) - binding.stickyMonthHeader.height).coerceAtMost(0).toFloat()
    }

    private fun timelineTile(group: RollGroup<ViewerItem>): MoonTimelineTile {
        val item = group.cover.value
        val jobs = group.entries.mapNotNull { (it.value as? ViewerItem.Pending)?.generation }
        val status = when {
            jobs.any { it.status == GenerationStatus.PROCESSING } -> "冲洗中"
            jobs.any { it.status == GenerationStatus.READY_TO_SAVE } -> "保存中"
            jobs.any { it.status == GenerationStatus.QUEUED } -> "已排队"
            jobs.isNotEmpty() -> "已暂停"
            else -> null
        }
        val isAi = group.cover.role == RollEntry.Role.RESULT
        val notYetDeveloped = !isAi && status == null && group.completed.isEmpty() &&
            group.cover.role == RollEntry.Role.ORIGINAL
        // 相册原图/成片区分（1.5.25）：每格都有明确标识，不靠猜。
        val tag = if (isAi && resultDetails[group.cover.key]?.title == VIEWER_REPAIR_TITLE) "修复成片"
            else if (isAi) "AI 成片" else if (group.cover.role == RollEntry.Role.LOCAL)
            resultDetails[group.cover.key]?.title?.takeIf { it.isNotBlank() } ?: "本地滤镜"
            else status ?: if (notYetDeveloped) "原片 · 尚未冲洗" else "原片"
        val description = if (isAi) "打开 AI 成片" else if (status != null) "打开原片，${MoonI18n.tr(this, status)}"
            else if (notYetDeveloped) "打开原片，尚未冲洗" else "打开原片"
        val uri = when (item) {
            is ViewerItem.Pending -> Uri.fromFile(File(item.generation.previewPath))
            is ViewerItem.Saved -> item.photo.uri
        }
        return MoonTimelineTile(group.id, item.stableId, uri, MoonI18n.tr(this, tag), isAi, MoonI18n.tr(this, description), group.source)
    }

    private var timelineChipState: Pair<RollFilter, String?>? = null

    private data class AlbumTab(val label: String, val filter: RollFilter?)

    private fun albumTabs(): List<AlbumTab> = buildList {
        add(AlbumTab(getString(R.string.moon_gallery_all), RollFilter(RollFilter.Kind.ALL)))
        add(AlbumTab(getString(R.string.show_original), RollFilter(RollFilter.Kind.ORIGINAL)))
        add(AlbumTab(getString(R.string.moon_camera_local_film), RollFilter(RollFilter.Kind.LOCAL)))
        add(AlbumTab(getString(R.string.moon_gallery_ai), RollFilter(RollFilter.Kind.DEVELOPED)))
        add(AlbumTab(getString(R.string.moon_gallery_footage), null))
    }

    private fun albumTabIndex(tabs: List<AlbumTab>): Int = tabs.indexOfFirst { tab ->
        if (timelineMedia == "video" || timelineMedia == "player") tab.filter == null
        else if (timelineMedia == null) tab.filter == rollFilter else false
    }

    private fun selectAlbumTab(tab: AlbumTab, direction: Int) {
        if (tab.filter == rollFilter && timelineMedia == null || tab.filter == null && timelineMedia == "video") return
        val surface = binding.timelineSwipeSurface
        surface.animate().cancel()
        surface.translationX = 0f
        surface.alpha = 1f
        if (tab.filter == null) showVideoRoll() else applyRollFilter(tab.filter)
        if (direction == 0 || !motionEnabled() || binding.rollTimelineOverlay.visibility != View.VISIBLE) return
        surface.translationX = dp(16f) * direction
        surface.alpha = .8f
        surface.animate().translationX(0f).alpha(1f).setDuration(165L)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    private fun renderTimelineFilterChips() {
        val state = rollFilter to timelineMedia
        if (timelineChipState == state) return
        timelineChipState = state
        val row = binding.timelineFilterChips
        val rail = binding.timelineCategories
        val oldX = rail.scrollX
        val tabs = albumTabs()
        val current = albumTabIndex(tabs)
        row.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            val selected = index == current
            row.addView(TextView(this).apply {
                text = tab.label
                isSelected = selected
                gravity = Gravity.CENTER
                textSize = 13f
                maxLines = 1
                setTextColor(getColor(if (selected) R.color.chrome_selected_fg else R.color.chrome_fg))
                setPadding(dp(11f).toInt(), 0, dp(11f).toInt(), 0)
                if (selected) setBackgroundResource(R.drawable.moon_mode_choice)
                setOnClickListener { selectAlbumTab(tab, (index - current).coerceIn(-1, 1)) }
                isFocusable = true
            }, LinearLayout.LayoutParams(-2, -1))
        }
        row.post {
            if (timelineChipState != state) return@post
            val active = if (current >= 0) row.getChildAt(current) else null
            val margin = dp(12f).toInt()
            val viewport = rail.width - rail.paddingLeft - rail.paddingRight
            val target = when {
                active == null || viewport <= 0 -> oldX
                active.left < oldX + margin -> active.left - margin
                active.right > oldX + viewport - margin -> active.right - viewport + margin
                else -> oldX
            }.coerceAtLeast(0)
            if (motionEnabled() && target != oldX) rail.smoothScrollTo(target, 0) else rail.scrollTo(target, 0)
        }
    }

    private fun refreshSelectionControls() {
        val canCompare = timelineMedia == null && rollFilter.kind == RollFilter.Kind.ORIGINAL
        binding.timelineSelectButton.visibility = if (canCompare) View.VISIBLE else View.GONE
        binding.timelineSelectButton.setText(if (rollSelecting) R.string.moon_burst_cancel_short else R.string.moon_burst_pick)
        binding.timelineSelectButton.contentDescription = getString(if (rollSelecting) R.string.moon_burst_cancel_short else R.string.moon_burst_title)
        binding.timelineDevelopButton.visibility = if (canCompare && rollSelecting) View.VISIBLE else View.GONE
        binding.timelineDevelopButton.text = getString(R.string.moon_burst_count, selectedSources.size)
        binding.timelineDevelopButton.isEnabled = selectedSources.size in MoonBurstQuality.MIN..MoonBurstQuality.MAX
        binding.timelineDevelopButton.alpha = if (binding.timelineDevelopButton.isEnabled) 1f else .45f
        timelineRecycler.notifySelectionChanged()
        refreshAlbumSelectBar()
    }

    private fun finishBurstReview() {
        selectedSources.clear()
        rollSelecting = false
        refreshSelectionControls()
    }

    private fun toggleRollSelection(uri: String) {
        if (uri in selectedSources) selectedSources.remove(uri)
        else if (selectedSources.size < MoonBurstQuality.MAX) selectedSources.add(uri)
        else showMoonNotice(getString(R.string.moon_burst_limit), Toast.LENGTH_SHORT)
        refreshSelectionControls()
    }

    private fun confirmBurstReview() {
        if (!rollSelecting || selectedSources.size !in MoonBurstQuality.MIN..MoonBurstQuality.MAX) return
        val selected = selectedSources.toList()
        AlertDialog.Builder(this).setTitle(R.string.moon_burst_title)
            .setMessage(R.string.moon_burst_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.moon_burst_compare) { _, _ ->
                if (rollSelecting && selectedSources.toList() == selected) analyzeBurst(selected)
            }.showMoonConfirmation(this, forceModern = true)
    }

    private fun analyzeBurst(selected: List<String>) {
        val dialog = AlertDialog.Builder(this).setTitle(R.string.moon_burst_title)
            .setMessage(R.string.moon_burst_processing).setNegativeButton(android.R.string.cancel, null)
            .showMoonConfirmation(this, forceModern = true)
        val canceled = java.util.concurrent.atomic.AtomicBoolean(false)
        dialog.setOnDismissListener { canceled.set(true) }
        galleryExecutor.execute {
            val frames = selected.map { raw ->
                if (canceled.get()) return@execute
                MoonBurstLocalReader.read(contentResolver, Uri.parse(raw))
            }
            val decision = if (frames.any { it == null }) null else MoonBurstQuality.choose(frames.filterNotNull())
            runOnUiThread {
                if (isDestroyed || isFinishing || !isAppResumed || canceled.get() || !dialog.isShowing ||
                    binding.rollTimelineOverlay.visibility != View.VISIBLE || !rollSelecting ||
                    selectedSources.toList() != selected || rollFilter.kind != RollFilter.Kind.ORIGINAL) {
                    if (!isDestroyed && dialog.isShowing) dialog.dismiss()
                    return@runOnUiThread
                }
                dialog.dismiss()
                val suggestion = (decision as? MoonBurstQuality.Result.Suggest)?.index?.let(selected::get)
                val message = when {
                    suggestion != null -> R.string.moon_burst_result
                    decision == null -> R.string.moon_burst_unreadable
                    (decision as MoonBurstQuality.Result.Decline).reason == MoonBurstQuality.Reason.DIFFERENT_SERIES ->
                        R.string.moon_burst_not_series
                    else -> R.string.moon_burst_no_clear
                }
                val result = AlertDialog.Builder(this).setTitle(R.string.moon_burst_title)
                    .setMessage(message).setNegativeButton(android.R.string.cancel, null)
                if (suggestion != null) result.setPositiveButton(R.string.moon_burst_view) { _, _ ->
                    if (!rollSelecting || selectedSources.toList() != selected || !isAppResumed ||
                        binding.rollTimelineOverlay.visibility != View.VISIBLE) return@setPositiveButton
                    val stableId = (viewerItems().firstOrNull {
                        it is ViewerItem.Saved && it.photo.uri.toString() == suggestion
                    })?.stableId ?: return@setPositiveButton
                    finishBurstReview()
                    openTimelineItem(stableId)
                }
                result.showMoonConfirmation(this, forceModern = true)
            }
        }
    }

    private fun showRollVersions() {
        val group = activeRollGroup() ?: return
        val entries = group.entries.sortedBy { it.role != RollEntry.Role.ORIGINAL }
        val virtualRoot = group.source?.let(Uri::parse)?.takeIf { uri ->
            entries.none { it.role == RollEntry.Role.ORIGINAL } && canReadPhotoUri(uri)
        }
        val labels = (if (virtualRoot == null) emptyList() else listOf("原片")) + entries.map { entry ->
            when (val item = entry.value) {
                is ViewerItem.Pending -> "${item.generation.statusLabelWithElapsed(this)} · ${jobTitle(item.generation)}"
                is ViewerItem.Saved -> savedVersionLabel(item, group, withTitle = true)
            }
        }
        val visible = displayedPhotoUri
        val shown = currentViewerItem() as? ViewerItem.Saved
        val target = shown?.photo?.uri
        val compare = target?.toString()?.let { key ->
            sequenceOf(resultDetails[key]?.inputUri,sourceLinks[key]).filterNotNull().map(Uri::parse).firstOrNull(::canReadPhotoUri)
        }
        val offset = if (virtualRoot == null) 0 else 1
        val active = if (virtualRoot != null && visible == virtualRoot) 0
            else entries.indexOfFirst { it.value.stableId == viewingId }.takeIf { it >= 0 }?.plus(offset) ?: -1
        val builder = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "照片版本"))
            .setSingleChoiceItems(labels.toTypedArray(),active) { dialog,index ->
                dialog.dismiss()
                if (virtualRoot != null && index == 0) selectViewerOriginal()
                else entries.getOrNull(index-offset)?.let(::selectViewerVersion)
            }.setNegativeButton(MoonI18n.tr(this, "关闭"),null)
        if (compare != null && target != null && compare != target)
            builder.setNeutralButton(MoonI18n.tr(this, "对照本次输入")) { _,_ -> showSideBySide(compare,target) }
        builder.showMoonConfirmation(this, forceModern = true)
    }


    private fun submitManualBatch(
        keys: List<String>, provider: ImageProvider, recipe: GradeRecipe,
        look: PhotoLook, quality: PhotoQuality, presetId: String, expectedRevision: String
    ) {
        withOverwriteConsent(keys.map(Uri::parse)) { granted ->
            submitManualBatchGranted(keys, provider, recipe, look, quality, presetId, expectedRevision, granted)
        }
    }

    private fun submitManualBatchGranted(
        keys: List<String>, provider: ImageProvider, recipe: GradeRecipe,
        look: PhotoLook, quality: PhotoQuality, presetId: String, expectedRevision: String,
        overwriteGranted: Set<Uri> = emptySet()
    ) {
        val canonicalCoverId = gradePresets.all().firstOrNull { it.id == presetId }?.let(::coverId)
        preparingManualCount++
        refreshSelectionControls()
        val nativeOriginals = appPhotos.filter { PhotoKind.of(it.displayName) == PhotoKind.ORIGINAL }.map { it.uri.toString() }.toSet()
        galleryExecutor.execute {
            val copies = keys.mapNotNull { key ->
                runCatching { key to ImageUtils.copyUriToPending(this, Uri.parse(key)) }.getOrNull()
            }
            runOnUiThread {
                preparingManualCount = (preparingManualCount - 1).coerceAtLeast(0)
                if (isDestroyed) {
                    copies.forEach { it.second.delete() }
                    return@runOnUiThread
                }
                var queued = 0
                copies.forEach { (key, source) ->
                    if (enqueueEnhancement(source, source, look, quality, provider, recipe, Uri.parse(key),
                            useCaptureTimeContext = key in nativeOriginals, schedule = false, expectedConfigRevision = expectedRevision, presetId = canonicalCoverId,
                            overwriteUri = Uri.parse(key).takeIf { it in overwriteGranted })) queued++
                    else source.delete()
                }
                if (queued > 0) {
                    gradePresets.noteUsed(presetId)
                    runCatching { GenerationWorkScheduler.enqueue(this) }.onFailure {
                        showMoonNotice(MoonI18n.tr(this, "已保存队列，请重新打开相机以恢复冲洗。"), Toast.LENGTH_LONG)
                    }
                }
                rollSelecting = false
                selectedSources.clear()
                refreshGenerationState()
                refreshSelectionControls()
                showMoonNotice(MoonI18n.tr(this, "已排队 $queued 张") + if (queued < keys.size) "，未加入 ${keys.size - queued} 张" else "", Toast.LENGTH_LONG)
            }
        }
    }

    private fun clearTimelineTiles() { timelineRecycler.activateImages(false) }

    private var returnAlbumAnchor: MoonTimelineAnchor? = null
    private fun openTimelineItem(stableId: String) {
        if (albumSelecting) {
            val group = rollGroups().firstOrNull { g -> g.entries.any { it.value.stableId == stableId } }
                ?: return
            if (!albumSelectedGroups.remove(group.id)) albumSelectedGroups.add(group.id)
            timelineRecycler.notifySelectionChanged()
            refreshAlbumSelectBar()
            return
        }
        val items = viewerItems()
        val index = items.indexOfFirst { it.stableId == stableId }
        if (index < 0) return
        if (rollSelecting) {
            val original = (items[index] as? ViewerItem.Saved)?.photo
            if (original != null && PhotoKind.of(original.displayName) == PhotoKind.ORIGINAL)
                toggleRollSelection(original.uri.toString())
            return
        }
        pendingSavedCopyFocus = null
        returnAlbumAnchor = timelineRecycler.saveAnchor() ?: returnAlbumAnchor
        viewerOpenedFromTimeline = true
        binding.rollTimelineOverlay.visibility = View.GONE
        clearTimelineTiles()
        binding.resultOverlay.visibility = View.VISIBLE
        binding.resultOverlay.bringToFront()
        showPhotoAt(index)
        updateProcessingIndicators()
    }

    private fun closePhotoViewer() {
        if (!viewerOpenedFromTimeline) {
            returnToCamera()
            return
        }
        binding.resultOverlay.visibility = View.GONE
        bindViewerSourceActions(null)
        previews.clear(binding.resultImage)
        clearViewerThumbs()
        viewingId = null
        binding.compareResultButton.visibility = View.GONE
        currentImportedOriginalUri = null
        showingImportedOriginal = false
        binding.generationEffect.stop()
        setResultZoom(1f, animated = false)
        binding.rollTimelineOverlay.visibility = View.VISIBLE
        binding.rollTimelineOverlay.bringToFront()
        renderRollTimeline(returnAlbumAnchor)
        updateProcessingIndicators()
    }

    private fun closeRollTimeline() {
        pendingSavedCopyFocus = null
        restoreViewerId = null
        restoreFilmDraft = null
        restoreTimelineAnchor = null
        returnAlbumAnchor = null
        binding.rollTimelineOverlay.visibility = View.GONE
        setTimelineMedia(null)
        viewerOpenedFromTimeline = false
        binding.stickyMonthHeader.visibility = View.INVISIBLE
        binding.stickyMonthHeader.translationY = 0f
        binding.stickyMonthHeader.tag = null
        clearTimelineTiles()
        timelineRecycler.setRows(emptyList(), null); lastTimelineRenderKey = null
        timelineLimit = TILE_PAGE_SIZE
        rollSelecting = false
        selectedSources.clear()
        exitAlbumSelecting(refresh = false)
        binding.frontCameraButton.visibility = View.GONE
        updateRotationSensorRegistration()
        if (!settingsOpen) resumeCameraSession()
    }

    private fun showPhotoAt(index: Int, keepZoom: Boolean = false) {
        val items = viewerItems()
        val item = items.getOrNull(index) ?: return
        if (!keepZoom) setResultZoom(1f, animated = false)
        currentPhotoIndex = index
        viewerChromeHidden = false
        viewingId = item.stableId
        showingImportedOriginal = false
        currentImportedOriginalUri = null
        refreshViewerPresentation(item)
        updateProcessingIndicators()
    }

    private fun refreshViewerPresentation(item: ViewerItem) {
        val viewerStartedAt = SystemClock.elapsedRealtime()
        val group = activeRollGroup()
        updateViewerVersionTabs()
        binding.viewerVersionsButton.visibility = View.GONE
        binding.viewerVersionsButton.text = MoonI18n.tr(this, if (group?.editions.isNullOrEmpty()) "版本" else "版本 ${group?.editions?.size}")
        binding.viewerVersionsButton.contentDescription = MoonI18n.tr(this, "选择同一张照片的版本")
        val aiResult = isViewerAiResult(item)
        val readOnlyCompare = showingImportedOriginal &&
            sequenceOf(group?.source, (item as? ViewerItem.Saved)?.photo?.uri?.toString()?.let(sourceLinks::get))
                .filterNotNull().map(Uri::parse).any(::canReadPhotoUri)
        val editablePhoto = item is ViewerItem.Saved && !readOnlyCompare
        val showSourceActions = editablePhoto && aiResult && !viewerChromeHidden
        val pendingOrderable = (item as? ViewerItem.Pending)?.generation?.let {
            it.status != GenerationStatus.PAUSED && it.originalGalleryUri != null
        } == true
        binding.viewerDevelopButton.visibility =
            if ((editablePhoto && !aiResult) || pendingOrderable) View.VISIBLE else View.GONE
        binding.viewerTextEditButton.visibility = if (editablePhoto && !aiResult) View.VISIBLE else View.GONE
        binding.viewerRepairButton.visibility = if (editablePhoto && !aiResult) View.VISIBLE else View.GONE
        bindViewerSourceActions((item as? ViewerItem.Saved)?.takeIf { showSourceActions })
        val showLocalFilm = (editablePhoto && !aiResult) ||
            (item as? ViewerItem.Pending)?.generation?.status == GenerationStatus.PAUSED
        binding.viewerFilmButton.visibility = if (showLocalFilm) View.VISIBLE else View.GONE
        val notYetDeveloped = item is ViewerItem.Saved && !aiResult &&
            group?.completed.isNullOrEmpty() && (group?.pending ?: 0) == 0
        binding.viewerDevelopButton.text = MoonI18n.tr(this, if (notYetDeveloped) "冲洗这张" else "选方案")
        binding.viewerDevelopButton.contentDescription =
            MoonI18n.tr(this, if (notYetDeveloped) "这张尚未冲洗，选择 AI 冲洗方案" else "选择 AI 冲洗方案，包含我的提示词")
        binding.viewerFilmButton.text = MoonI18n.tr(this, if (item is ViewerItem.Pending) "处理任务" else "滤镜")
        when (item) {
            is ViewerItem.Pending -> {
                refreshPendingBadge(item.generation)
                updateResultActions(canShare = false, canDelete = false)
                binding.compareResultButton.visibility = View.GONE
            }

            is ViewerItem.Saved -> {
                val key = item.photo.uri.toString()
                val original = sequenceOf(
                    if (showingImportedOriginal) group?.source else resultDetails[key]?.inputUri,
                    sourceLinks[key]).filterNotNull().map(Uri::parse).firstOrNull(::canReadPhotoUri)
                currentImportedOriginalUri = original
                if (original != null && showingImportedOriginal) {
                    showResultPreview(original, "原片")
                    binding.compareResultButton.visibility = View.VISIBLE
                    binding.compareResultButton.text = MoonI18n.tr(this, "看成片")
                    updateResultActions(canShare = true, canDelete = false)
                } else {
                    showingImportedOriginal = false
                    val baseLabel = savedVersionLabel(item, group)
                    showResultPreview(item.photo.uri,
                        if (notYetDeveloped && baseLabel in setOf("原片", "照片")) "$baseLabel · 尚未冲洗"
                        else baseLabel)
                    binding.compareResultButton.visibility = if (original != null) View.VISIBLE else View.GONE
                    binding.compareResultButton.text = MoonI18n.tr(this, "对比")
                    updateResultActions(canShare = true, canDelete = true)
                }
            }
        }
        updateGroupPosition()
        val coverAction = !viewerChromeHidden && item is ViewerItem.Saved
        binding.viewerCoverMenu.visibility = if (coverAction) View.VISIBLE else View.GONE
        (binding.resultPosition.layoutParams as FrameLayout.LayoutParams).let { params ->
            val margin = dp(if (coverAction) 52f else 12f).toInt()
            if (params.marginEnd != margin) { params.marginEnd = margin; binding.resultPosition.layoutParams = params }
        }
        binding.viewerActionRow.visibility = if (viewerChromeHidden) View.GONE else View.VISIBLE
        binding.closeResultButton.visibility = if (viewerChromeHidden) View.GONE else View.VISIBLE
        binding.viewerTopShade.visibility = if (viewerChromeHidden) View.GONE else View.VISIBLE
        ViewCompat.setStateDescription(binding.resultImage, if (viewerChromeHidden) "工具栏已隐藏" else "工具栏已显示")
        binding.resultAiMark.visibility = View.GONE
        if (viewerChromeHidden) {
            binding.resultTypeBadge.visibility = View.GONE
            binding.resultPosition.visibility = View.GONE
        } else {
            binding.resultTypeBadge.visibility = View.VISIBLE
            val more = group != null && (group.entries.size > 1 || group.source != null && currentImportedOriginalUri != null)
            binding.resultTypeBadge.isClickable = more
            binding.resultTypeBadge.isFocusable = more
            if (more) {
                val title = binding.resultTypeBadge.text.toString()
                binding.resultTypeBadge.text = "$title  ⌄"
                binding.resultTypeBadge.contentDescription = MoonI18n.tr(this, "$title，选择同一张照片的版本")
            } else binding.resultTypeBadge.contentDescription = null
            if (isViewerAiResult(item) && !showingImportedOriginal) {
                val uri = (item as ViewerItem.Saved).photo.uri
                val recipe = viewerRecipe(uri)
                val record = resultDetails[uri.toString()]
                val title = if (record?.title == VIEWER_REPAIR_TITLE) "修复成片"
                    else if (record?.textEdit == true) "文字改图"
                    else record?.title?.takeIf { it.isNotBlank() } ?: recipe?.title ?: "方案未知"
                binding.resultTypeBadge.visibility = View.GONE
                binding.viewerRecipeTitle.text = MoonI18n.tr(this, title) + if (more) "  ⌄" else ""
                binding.viewerRecipeTitle.isClickable = more
                binding.viewerRecipeTitle.isFocusable = more
                binding.viewerRecipeTitle.contentDescription = if (more)
                    MoonI18n.tr(this, "$title，选择同一张照片的版本") else null
                binding.viewerRecipeRow.visibility = View.VISIBLE
                renderViewerRecipeFavorite(recipe)
                fitViewerTitle()
                return
            }
        }
        binding.viewerRecipeRow.visibility = View.GONE
        fitViewerTitle()
    }

    private fun isViewerAiResult(item: ViewerItem): Boolean = item is ViewerItem.Saved &&
        (PhotoKind.of(item.photo.displayName) == PhotoKind.GENERATED ||
            activeRollGroup()?.entries?.any { it.value.stableId == item.stableId && it.role == RollEntry.Role.RESULT } == true)

    private fun viewerRecipe(uri: Uri): ViewerRecipeIdentity? {
        val detail = resultDetails[uri.toString()] ?: return null
        if (detail.textEdit) return null // One-off direction isn't a collectible preset.
        val candidates = gradePresets.all().map {
            ViewerRecipeIdentity(it.id, coverId(it), it.recipe.title, it.recipe.category.id)
        }
        return resolveViewerRecipe(detail.presetId, candidates)
    }

    private fun renderViewerRecipeFavorite(recipe: ViewerRecipeIdentity?) {
        binding.viewerRecipeFavorite.visibility = if (recipe == null) View.GONE else View.VISIBLE
        if (recipe == null) return
        val saved = recipe.isFavorite(gradePresets.favoriteIds())
        binding.viewerRecipeFavorite.isSelected = saved
        binding.viewerRecipeFavorite.setImageResource(
            if (saved) R.drawable.moon_viewer_star_on else R.drawable.moon_viewer_star_off
        )
        binding.viewerRecipeFavorite.setColorFilter(getColor(R.color.chrome_fg))
        binding.viewerRecipeFavorite.contentDescription =
            if (saved) "取消收藏方案：${recipe.title}" else "收藏方案：${recipe.title}"
    }

    private fun toggleCurrentRecipeFavorite() {
        val item = currentViewerItem() as? ViewerItem.Saved ?: return
        if (viewerChromeHidden || showingImportedOriginal || !isViewerAiResult(item)) return
        val recipe = viewerRecipe(item.photo.uri) ?: return
        val favorites = gradePresets.favoriteIds()
        if (gradePresets.setFavorites(recipe.toggledFavorites(favorites))) {
            playHaptic(HapticCue.SELECT)
            showMoonNotice(if (recipe.isFavorite(favorites)) "已取消收藏方案" else "已收藏方案", Toast.LENGTH_SHORT)
        } else showMoonNotice(MoonI18n.tr(this, "收藏未保存，请重试"), Toast.LENGTH_SHORT)
        renderViewerRecipeFavorite(recipe)
    }

    private fun isCreativeVersion(key: String?): Boolean = key?.let {
        resultDetails[it]?.let { result -> (result.category ?: knownRecipeCategories[result.title])?.creative } == true
    } ?: false

    private val viewerThumbs = mutableListOf<ImageView>()
    private fun clearViewerThumbs() {
        viewerThumbs.forEach(previews::clear)
        viewerThumbs.clear()
    }

    private fun updateViewerVersionTabs() {
        clearViewerThumbs()
        binding.viewerThumbRow.removeAllViews()
        binding.viewerVersionTabs.visibility = View.GONE
        binding.viewerThumbScroller.visibility = View.GONE
        listOf(binding.resultImage, binding.generationEffect).forEach { view ->
            val p = view.layoutParams as FrameLayout.LayoutParams
            val top = if (viewerChromeHidden) 0 else dp(43f).toInt()
            val primaryActions = currentViewerItem()?.let(::isViewerAiResult) == true && !showingImportedOriginal
            val bottom = if (viewerChromeHidden) 0 else dp(if (primaryActions) 108f else 52f).toInt()
            if (p.topMargin != top || p.bottomMargin != bottom) {
                p.topMargin = top
                p.bottomMargin = bottom
                view.layoutParams = p
            }
        }
    }

    private fun canReadPhotoUri(uri: Uri): Boolean =
        appPhotos.any { it.uri == uri } || contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private fun selectViewerVersion(entry: RollEntry<ViewerItem>) {
        if (viewingId == entry.value.stableId && !showingImportedOriginal) return
        val index = viewerItems().indexOfFirst { it.stableId == entry.value.stableId }
        val keep = entry.role != RollEntry.Role.PENDING && currentViewerItem() is ViewerItem.Saved &&
            !isCreativeVersion(entry.key) && (showingImportedOriginal || !isCreativeVersion(viewingId))
        if (index >= 0) showPhotoAt(index, keepZoom = keep)
    }

    private fun selectViewerOriginal() {
        if (showingImportedOriginal) return
        val group = activeRollGroup() ?: return
        val entry = group.entries.firstOrNull { it.role == RollEntry.Role.ORIGINAL }
        if (entry != null) selectViewerVersion(entry)
        else if (currentViewerItem() is ViewerItem.Saved && group.source != null) {
            if (isCreativeVersion(viewingId)) setResultZoom(1f, animated = false)
            showingImportedOriginal = true
            currentImportedOriginalUri = Uri.parse(group.source)
            currentViewerItem()?.let(::refreshViewerPresentation)
        }
    }

    private fun updateGroupPosition() {
        val groups = visibleRollGroups()
        val index = groups.indexOfFirst { group -> group.entries.any { it.value.stableId == viewingId } }
        binding.resultPosition.visibility = if (index < 0) View.GONE else View.VISIBLE
        binding.resultPosition.text = if (index < 0) "" else "${index + 1} / ${groups.size}"
        binding.resultPosition.contentDescription = if (index < 0) null else getString(R.string.moon_photo_position, index + 1, groups.size)
    }

    private fun savedVersionLabel(
        item: ViewerItem.Saved, group: RollGroup<ViewerItem>?, withTitle: Boolean = false
    ): String {
        val entry = group?.entries?.firstOrNull { it.value.stableId == item.stableId }
        if (entry == null || entry.role !in setOf(RollEntry.Role.RESULT, RollEntry.Role.LOCAL)) return PhotoKind.of(item.photo.displayName).label
        val version = group.versionOf(entry)
        val kind = if (entry.role == RollEntry.Role.LOCAL) "本地滤镜" else "AI"
        val detail = resultDetails[entry.key]
        val base = if (group.source == null) kind else "$kind · 版本 $version"
        val source = if (detail?.agent == true && withTitle) " · Agent 导入 · 模型未记录" else ""
        val title = detail?.title?.takeIf { it.isNotBlank() }
        return (if (withTitle && title != null) "$base · $title" else base) + source
    }

    private fun refreshPendingBadge(job: PendingGeneration) {
        showResultPreview(Uri.fromFile(File(job.previewPath)), "原片 · ${job.status.label(this)}")
        updateResultActions(canShare = false, canDelete = job.status == GenerationStatus.PAUSED)
    }

    private fun showResultPreview(uri: Uri, label: String) {
        displayedPhotoUri = uri
        val isAi = label == "AI" || label.startsWith("AI ·")
        binding.resultTypeBadge.text = MoonI18n.tr(this, label)
        binding.resultTypeBadge.visibility = if (isAi) View.GONE else View.VISIBLE
        binding.resultAiMark.visibility = if (isAi) View.VISIBLE else View.GONE
        binding.resultImage.contentDescription = MoonI18n.tr(this, label)
        val edge = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels).coerceIn(1080, 2400)
        previews.show(binding.resultImage, uri, edge, false) { loaded ->
            if (!loaded) {
                if (!viewerChromeHidden && binding.viewerRecipeRow.visibility != View.VISIBLE) {
                    binding.resultTypeBadge.visibility = View.VISIBLE
                    binding.resultTypeBadge.text = MoonI18n.tr(this, "$label · 无法读取")
                }
                binding.resultAiMark.visibility = View.GONE
                binding.resultImage.contentDescription = MoonI18n.tr(this, "$label · 无法读取")
            } else {
                val zoom = resultScale
                if (zoom > 1f) {
                    clampResultTranslation()
                    applyResultTransform(animated = false)
                }
            }
        }
    }

    private fun toggleImportedComparison() {
        val item = currentViewerItem() as? ViewerItem.Saved ?: return
        val original = currentImportedOriginalUri
        if (original == null) {
            val result = activeRollGroup()?.editions?.firstOrNull() ?: return
            selectViewerVersion(result)
            return
        }
        if (!showingImportedOriginal && isCreativeVersion(item.photo.uri.toString())) {
            showSideBySide(original, item.photo.uri)
            return
        }
        if (isCreativeVersion(item.photo.uri.toString())) setResultZoom(1f, animated = false)
        showingImportedOriginal = !showingImportedOriginal
        refreshViewerPresentation(item)
        playHaptic(HapticCue.SELECT)
    }

    private fun showSideBySide(original: Uri, result: Uri) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12f).toInt(), 0, dp(12f).toInt(), 0)
        }
        val visibleHeight = binding.resultOverlay.height.takeIf { it > 0 }
            ?: resources.displayMetrics.heightPixels
        // Preserve title/buttons at large font sizes and on short landscape windows.
        val photoHeight = (visibleHeight * 0.42f).toInt().coerceAtMost(dp(255f).toInt())
        val photos = listOf(original to "本次输入", result to "AI 成片").map { (uri, title) ->
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4f).toInt(), 0, dp(4f).toInt(), 0)
            }
            val label = TextView(this).apply { text = title; gravity = Gravity.CENTER; textSize = 11.5f }
            val photo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = title }
            panel.addView(label, LinearLayout.LayoutParams(-1, -2))
            panel.addView(photo, LinearLayout.LayoutParams(-1, photoHeight))
            row.addView(panel, LinearLayout.LayoutParams(0, -2, 1f))
            previews.show(photo, uri, 720, false) { loaded -> if (!loaded) label.text = MoonI18n.tr(this, "$title · 无法读取") }
            photo
        }
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "本次输入与 AI 成片")).setView(row)
            .setPositiveButton(MoonI18n.tr(this, "关闭"), null).showMoonConfirmation(this, forceModern = true)
            .setOnDismissListener { photos.forEach(previews::clear) }
    }

    private fun updateResultActions(canShare: Boolean, canDelete: Boolean) {
        binding.deleteResultButton.visibility = if (canDelete) View.VISIBLE else View.GONE
        binding.shareResultButton.visibility = if (canShare) View.VISIBLE else View.GONE
    }

    private fun updateQueueButton() {
        val active = pendingGenerations.count { it.status != GenerationStatus.PAUSED }
        val paused = pendingGenerations.size - active
        binding.timelineQueueButton.visibility = if (active + paused > 0) View.VISIBLE else View.GONE
        binding.timelineQueueButton.text = MoonI18n.tr(this, when {
            active > 0 -> "● 冲洗中 $active"
            paused > 0 -> "● 已暂停 $paused"
            else -> "冲洗队列"
        })
        // 相机页队列状态点（1.5.25）：不锁死拍摄，点进队列页；失败/暂停同属暂停态。
        binding.queueStatusDot.visibility = if (active + paused > 0) View.VISIBLE else View.GONE
        binding.queueStatusDot.text = when {
            active > 0 && paused > 0 -> "● $active · ⏸ $paused"
            active > 0 -> "● $active"
            else -> "⏸ $paused"
        }
        binding.queueStatusDot.contentDescription =
            MoonI18n.tr(this, "冲洗队列，") + queueSummary(this, pendingGenerations).ifBlank { "没有任务" }
        binding.timelineQueueButton.contentDescription =
            MoonI18n.tr(this, "冲洗队列，") + queueSummary(this, pendingGenerations).ifBlank { "没有任务" }
    }

    private fun updateProcessingIndicators() {
        updateQueueButton()
        if (!isAppResumed) {
            binding.thumbnailLoadingBorder.stop()
            binding.resultProcessingAnimation.stop()
            binding.resultProcessingIndicator.visibility = View.GONE
            binding.generationEffect.stop()
            return
        }

        if (binding.resultOverlay.visibility == View.VISIBLE) {
            binding.thumbnailLoadingBorder.stop()
            val currentItem = currentViewerItem()
            val isPendingPhoto = currentItem is ViewerItem.Pending
            if (isPendingPhoto) {
                binding.resultProcessingIndicator.visibility = View.VISIBLE
                val pending = (currentItem as ViewerItem.Pending).generation
                val isPaused = pending.status == GenerationStatus.PAUSED
                binding.resultProcessingText.text = MoonI18n.tr(this, when (pending.status) {
                    GenerationStatus.PAUSED -> "冲洗已暂停 · 查看原因"
                    GenerationStatus.QUEUED -> if (pending.autoRecoverRounds > 0)
                        "恢复冲洗中 · ${jobServiceLabel(this, pending)}"
                    else "等待联网或可用冲洗名额 · ${jobServiceLabel(this, pending)}"
                    GenerationStatus.PROCESSING -> "正在处理 · ${jobServiceLabel(this, pending)}"
                    GenerationStatus.READY_TO_SAVE -> "正在保存成片"
                })
                if (isPaused) {
                    binding.resultProcessingAnimation.stop()
                    binding.generationEffect.stop()
                } else {
                    binding.resultProcessingAnimation.start()
                    binding.generationEffect.start()
                }
            } else {
                binding.resultProcessingAnimation.stop()
                binding.resultProcessingIndicator.visibility = View.GONE
                binding.generationEffect.stop()
            }
        } else {
            binding.resultProcessingAnimation.stop()
            binding.resultProcessingIndicator.visibility = View.GONE
            binding.generationEffect.stop()
            if (pendingJobs > 0) binding.thumbnailLoadingBorder.start()
            else binding.thumbnailLoadingBorder.stop()
        }
        updateFoldPreviewPanel()
    }

    private fun setResultZoom(scale: Float, animated: Boolean) {
        resultScale = scale
        resultTranslationX = 0f
        resultTranslationY = 0f
        applyResultTransform(animated)
    }

    private fun zoomResultAround(
        factor: Float, previousX: Float, previousY: Float, currentX: Float, currentY: Float,
        animated: Boolean = false
    ) {
        val image = binding.resultImage
        if (image.width <= 0 || image.height <= 0) return
        val target = ViewerZoom(resultScale, resultTranslationX, resultTranslationY)
            .zoomAround(factor, previousX, previousY, currentX, currentY, image.width / 2f, image.height / 2f)
        resultScale = target.scale
        resultTranslationX = target.x
        resultTranslationY = target.y
        clampResultTranslation()
        applyResultTransform(animated)
    }

    private fun clampResultTranslation() {
        val image = binding.resultImage
        val drawable = image.drawable ?: return
        val clamped = ViewerZoom(resultScale, resultTranslationX, resultTranslationY).clamp(
            image.width.toFloat(), image.height.toFloat(),
            drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat()
        )
        resultTranslationX = clamped.x
        resultTranslationY = clamped.y
    }

    private fun applyResultTransform(animated: Boolean) {
        binding.resultImage.animate().cancel()
        binding.resultImage.pivotX = binding.resultImage.width / 2f
        binding.resultImage.pivotY = binding.resultImage.height / 2f
        if (animated) {
            binding.resultImage.animate()
                .scaleX(resultScale)
                .scaleY(resultScale)
                .translationX(resultTranslationX)
                .translationY(resultTranslationY)
                .setDuration(190)
                .start()
        } else {
            binding.resultImage.scaleX = resultScale
            binding.resultImage.scaleY = resultScale
            binding.resultImage.translationX = resultTranslationX
            binding.resultImage.translationY = resultTranslationY
        }
    }

    private fun viewerOriginalSource(item: ViewerItem.Saved): Uri? {
        val knownEditions = buildSet {
            addAll(resultDetails.keys)
            appPhotos.forEach { photo ->
                if (PhotoKind.of(photo.displayName) in setOf(PhotoKind.GENERATED, PhotoKind.LOCAL)) add(photo.uri.toString())
            }
        }
        return viewerDevelopOriginal(item.photo.uri.toString(), sourceLinks, knownEditions)
            ?.let(Uri::parse)?.takeIf { it.scheme == "content" }
    }

    private fun bindViewerSourceActions(item: ViewerItem.Saved?) {
        binding.viewerSourceActions.visibility = if (item == null) View.GONE else View.VISIBLE
        if (item == null) {
            previews.clear(binding.viewerSourceOriginalThumb)
            previews.clear(binding.viewerSourceCurrentThumb)
            return
        }
        val original = viewerOriginalSource(item)
        fun showOriginalState(available: Boolean) {
            binding.viewerSourceOriginalLabel.setText(if (available) R.string.moon_source_original_action else R.string.moon_source_original_missing)
            binding.viewerSourceOriginalAction.contentDescription = getString(
                if (available) R.string.moon_source_original_description else R.string.moon_source_missing_description
            )
        }
        binding.viewerSourceOriginalAction.isEnabled = checkingOriginalItem != item.stableId
        binding.viewerSourceOriginalAction.alpha = if (checkingOriginalItem == item.stableId) .55f else 1f
        binding.viewerSourceCurrentAction.contentDescription = getString(R.string.moon_source_current_description)
        showOriginalState(original != null)
        if (original == null) previews.clear(binding.viewerSourceOriginalThumb)
        else previews.show(binding.viewerSourceOriginalThumb, original, 96, true, ::showOriginalState)
        previews.show(binding.viewerSourceCurrentThumb, item.photo.uri, 96, true)
    }

    private var checkingOriginalItem: String? = null

    private fun showViewerOriginalDevelop(item: ViewerItem.Saved) {
        if (viewerChromeHidden || showingImportedOriginal || checkingOriginalItem == item.stableId) return
        val original = viewerOriginalSource(item)
        fun unavailable() = showError(MoonI18n.tr(this, "无法读取原图"),
            "原图可能已删除、未关联或失去读取权限。当前成片不会被用来套方案。如果原图还在系统相册，可从原图重新发起冲洗。")
        if (original == null) { unavailable(); return }
        checkingOriginalItem = item.stableId
        binding.viewerSourceOriginalAction.isEnabled = false
        binding.viewerSourceOriginalAction.alpha = .55f
        galleryExecutor.execute {
            val readable = runCatching {
                contentResolver.openInputStream(original)?.use { it.read() >= 0 } == true
            }.getOrDefault(false)
            runOnUiThread {
                if (checkingOriginalItem == item.stableId) checkingOriginalItem = null
                if (isDestroyed || isFinishing || viewerChromeHidden || showingImportedOriginal ||
                    currentViewerItem()?.stableId != item.stableId || binding.resultOverlay.visibility != View.VISIBLE) return@runOnUiThread
                binding.viewerSourceOriginalAction.isEnabled = true
                binding.viewerSourceOriginalAction.alpha = 1f
                if (readable) showAgentPanel(original, project = original, fromOriginal = true, browseAll = true)
                else unavailable()
            }
        }
    }

    private fun showViewerTextEdit() {
        val shown = currentViewerItem() as? ViewerItem.Saved ?: return
        if (viewerChromeHidden || showingImportedOriginal) return
        val group = activeRollGroup()
        fun mediaUri(raw: String?) = raw?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        val target = viewerTextEditTarget(
            displayedPhotoUri?.takeIf { it.scheme == "content" }, mediaUri(group?.source), mediaUri(group?.id)
        ) ?: return
        val provider = editingProvider()
        if (provider == null) {
            AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "文字改图未配置"))
                .setMessage(MoonI18n.tr(this, "文字改图需要已配置的在线图生图服务。当前未上传照片。"))
                .setNegativeButton(MoonI18n.tr(this, "返回"), null)
                .setPositiveButton(MoonI18n.tr(this, "设置 AI 服务")) { _, _ ->
                    showSettings(firstRun = false); settingsUi.show(MoonSettingsPanel.Page.SERVICE)
                }.showMoonConfirmation(this, forceModern = settingsOpen)
            return
        }
        val authorizedRevision = imageConfigRevision(provider)
        val palette = retroPaletteOrNull()
        val ink = palette?.ink ?: getColor(R.color.chrome_fg)
        val muted = palette?.muted ?: getColor(R.color.muted_white)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f).toInt(), dp(6f).toInt(), dp(20f).toInt(), dp(4f).toInt())
        }
        val targetLabel = when {
            isViewerAiResult(shown) || PhotoKind.of(shown.photo.displayName) == PhotoKind.LOCAL -> "当前成片"
            else -> "当前原片"
        }
        val sourceRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = targetLabel
            setBackgroundColor(palette?.panel ?: getColor(R.color.surface_container_high))
        }
        sourceRow.addView(image, LinearLayout.LayoutParams(dp(50f).toInt(), dp(50f).toInt()).apply { marginEnd = dp(12f).toInt() })
        val sourceLabel = TextView(this).apply {
            text = MoonI18n.tr(this, "用$targetLabel"); textSize = 13f; setTextColor(ink)
        }
        sourceRow.addView(sourceLabel, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(sourceRow)
        val editor = EditText(this).apply {
            setTextColor(ink)
            setHintTextColor(muted)
            textSize = 14f
            hint = MoonI18n.tr(this, "例如：去掉右边的路人，其他内容不变")
            contentDescription = MoonI18n.tr(this, "输入想改的内容")
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 4
            filters = arrayOf(android.text.InputFilter.LengthFilter(VIEWER_TEXT_EDIT_LIMIT))
        }
        content.addView(editor, LinearLayout.LayoutParams(-1, -2))
        content.addView(TextView(this).apply {
            text = if (MoonCloud.enabled(this@MainActivity))
                "官方冲洗 · 本次扣 ${MoonCloud.pointsFor(this@MainActivity)} 点" +
                    (MoonCloud.cachedPoints(this@MainActivity)?.let { "，余额约 $it 点" } ?: "") +
                    "。确认才上传，失败自动退点。成片另存为同组新版本，不覆盖旧图。"
            else "确认后将照片副本和文字发给 ${provider.displayName} · ${activeImageModel(provider)}，可能扣费。成片另存为同组新版本，不覆盖旧图。"
            setTextColor(muted)
            textSize = 11.5f
        }, LinearLayout.LayoutParams(-1, -2))
        val dialog = AlertDialog.Builder(this).setTitle(VIEWER_TEXT_EDIT_TITLE)
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setNegativeButton(MoonI18n.tr(this, "取消"), null).setPositiveButton(MoonI18n.tr(this, "确认发送"), null)
            .showMoonConfirmation(this, forceModern = settingsOpen)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { previews.clear(image) }
        val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        var ready = false
        fun updateSubmit() { submit.isEnabled = ready && viewerTextEditRecipe(editor.text.toString()) != null }
        editor.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateSubmit()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        submit.setOnClickListener {
            val recipe = viewerTextEditRecipe(editor.text.toString()) ?: return@setOnClickListener
            if (!ready || shown.stableId != currentViewerItem()?.stableId || displayedPhotoUri != target.input) {
                showError(MoonI18n.tr(this, "照片已切换"), "请回到想改的图片再打开文字改图。没有发送。")
                return@setOnClickListener
            }
            confirmOnlineVersion(target.input, target.project, provider, recipe, presetId = null,
                confirmedRevision = authorizedRevision, textEdit = true) { dialog.dismiss() }
        }
        updateSubmit()
        previews.show(image, target.input, 180, true) { loaded ->
            ready = loaded
            if (!loaded) {
                image.contentDescription = MoonI18n.tr(this, "$targetLabel · 无法读取")
                sourceLabel.text = MoonI18n.tr(this, "${targetLabel}无法读取，未发送")
            }
            updateSubmit()
        }
    }

    /** 画面修复：去杂物/去水印，仅限用户自己的图片，勾选声明后才可提交。 */
    private fun showViewerRepair() {
        val shown = currentViewerItem() as? ViewerItem.Saved ?: return
        if (viewerChromeHidden || showingImportedOriginal) return
        val group = activeRollGroup()
        fun mediaUri(raw: String?) = raw?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        val target = viewerTextEditTarget(
            displayedPhotoUri?.takeIf { it.scheme == "content" }, mediaUri(group?.source), mediaUri(group?.id)
        ) ?: return
        if (!MoonCloud.enabled(this)) {
            AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "画面修复"))
                .setMessage(MoonI18n.tr(this, "画面修复走官方冲洗通道（快速档，每次扣 1 点，失败自动退点）。请先在设置里开启官方冲洗。当前未上传照片。"))
                .setNegativeButton(MoonI18n.tr(this, "返回"), null)
                .setPositiveButton(MoonI18n.tr(this, "去设置")) { _, _ ->
                    showSettings(firstRun = false); settingsUi.show(MoonSettingsPanel.Page.SERVICE)
                }.showMoonConfirmation(this, forceModern = settingsOpen)
            return
        }
        val provider = editingProvider() ?: return
        val authorizedRevision = imageConfigRevision(provider)
        val palette = retroPaletteOrNull()
        val ink = palette?.ink ?: getColor(R.color.chrome_fg)
        val muted = palette?.muted ?: getColor(R.color.muted_white)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f).toInt(), dp(6f).toInt(), dp(20f).toInt(), dp(4f).toInt())
        }
        content.addView(TextView(this).apply {
            text = MoonI18n.tr(this, "去除画面中的水印文字与杂物，自然补全背景，主体与构图不变。结果另存为新图（修复成片），不覆盖原图。")
            textSize = 13f; setTextColor(ink)
        }, LinearLayout.LayoutParams(-1, -2))
        val declaration = android.widget.CheckBox(this).apply {
            text = MoonI18n.tr(this, "这是我自己的图片")
            textSize = 14f; setTextColor(ink)
            contentDescription = MoonI18n.tr(this, "声明这是我自己的图片")
        }
        content.addView(declaration, LinearLayout.LayoutParams(-1, -2))
        content.addView(TextView(this).apply {
            text = MoonI18n.tr(this, "官方冲洗 · 快速档，本次扣 1 点") +
                (MoonCloud.cachedPoints(this@MainActivity)?.let { "，余额约 $it 点" } ?: "") +
                "。确认才上传，失败自动退点。请勿用于去除他人作品的署名或版权标识。"
            setTextColor(muted); textSize = 11.5f
        }, LinearLayout.LayoutParams(-1, -2))
        val dialog = AlertDialog.Builder(this).setTitle(VIEWER_REPAIR_TITLE)
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setNegativeButton(MoonI18n.tr(this, "取消"), null).setPositiveButton(MoonI18n.tr(this, "开始修复"), null)
            .showMoonConfirmation(this, forceModern = settingsOpen)
        val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        submit.isEnabled = false
        declaration.setOnCheckedChangeListener { _, checked -> submit.isEnabled = checked }
        submit.setOnClickListener {
            if (!declaration.isChecked) return@setOnClickListener
            if (shown.stableId != currentViewerItem()?.stableId || displayedPhotoUri != target.input) {
                showError(MoonI18n.tr(this, "照片已切换"), "请回到想修复的图片再打开画面修复。没有发送。")
                return@setOnClickListener
            }
            confirmOnlineVersion(target.input, target.project, provider, viewerRepairRecipe(),
                presetId = null, confirmedRevision = authorizedRevision, textEdit = true,
                forceFastTier = true, allowOverwrite = false) { dialog.dismiss() }
        }
    }

    private fun showAgentPanel(
        source: Uri, project: Uri = source, preset: GradePreset? = null,
        fromOriginal: Boolean = false, browseAll: Boolean = false
    ) {
        val handoff = AgentHandoff(this)
        val provider = editingProvider()
        val external = selectedImageProvider() == ImageProvider.LOCAL
        var pending = handoff.recent().firstOrNull { it.project == project && it.source == source }
        fun matchingJobs() = photoDevelopJobs(source, project)
        fun activeJob() = matchingJobs().firstOrNull { it.status != GenerationStatus.PAUSED }
        fun pausedJob() = matchingJobs().firstOrNull { it.status == GenerationStatus.PAUSED }
        var chosen = preset
        var choices = gradePresets.all()
        var favoriteIds = gradePresets.favoriteIds()
        var archive = gradePresets.archive
        val mine = MoonRecipeSubjects.personalTab
        val viewerAtOpen = currentViewerItem()?.takeIf { binding.resultOverlay.visibility == View.VISIBLE }
        val previewAtOpen = displayedPhotoUri
        fun samePhoto(): Boolean = !isDestroyed && !isFinishing && (viewerAtOpen == null ||
            (binding.resultOverlay.visibility == View.VISIBLE && !showingImportedOriginal &&
                displayedPhotoUri == previewAtOpen && currentViewerItem()?.stableId == viewerAtOpen.stableId))
        val storedInput = (viewerAtOpen as? ViewerItem.Saved)?.photo?.takeIf { it.uri == source }
        val kind = storedInput?.let { PhotoKind.of(it.displayName) }
        val target = when {
            fromOriginal -> recipeCopy("使用最初原片")
            kind == PhotoKind.LOCAL -> recipeCopy("使用当前滤镜版")
            source != project || kind == PhotoKind.GENERATED -> recipeCopy("使用当前成片")
            else -> recipeCopy("使用当前原片")
        }
        val ui = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f).toInt(), dp(12f).toInt(), dp(18f).toInt(), dp(20f).toInt())
            setBackgroundColor(getColor(R.color.chrome_bg))
        }
        fun label(value: String, size: Float = 14f, muted: Boolean = false) = TextView(this).apply {
            text = MoonI18n.tr(this, value); textSize = size
            setTextColor(getColor(if (muted) R.color.muted_white else R.color.chrome_fg))
        }
        val title = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val sheetHeading = label(recipeCopy("选冲洗方案"), 19f).apply { gravity = Gravity.CENTER_VERTICAL }
        title.addView(sheetHeading, LinearLayout.LayoutParams(0, dp(48f).toInt(), 1f))
        val close = androidx.appcompat.widget.AppCompatImageButton(this).apply {
            contentDescription = recipeCopy("关闭 AI 冲洗")
            setImageDrawable(MoonLineIcon("close", getColor(R.color.chrome_fg)))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(dp(12f).toInt(), dp(12f).toInt(), dp(12f).toInt(), dp(12f).toInt())
        }
        title.addView(close, LinearLayout.LayoutParams(dp(48f).toInt(), dp(48f).toInt()))
        ui.addView(title)
        val sourceRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val crop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = target }
        sourceRow.addView(crop, LinearLayout.LayoutParams(dp(52f).toInt(), dp(52f).toInt()).apply { marginEnd = dp(12f).toInt() })
        val info = label(target)
        sourceRow.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        ui.addView(sourceRow)
        val reviewPaused = androidx.appcompat.widget.AppCompatButton(this).apply {
            text = getString(R.string.moon_photo_develop_review_paused)
            isAllCaps = false
            minHeight = dp(48f).toInt()
        }
        ui.addView(reviewPaused, LinearLayout.LayoutParams(-1, -2))
        val recipeSearch = android.widget.EditText(this).apply {
            hint = recipeCopy("搜索方案")
            contentDescription = recipeCopy("搜索方案")
            setSingleLine(true)
            textSize = 13f
            minHeight = dp(48f).toInt()
        }
        val refreshPack = label(recipeCopy("刷新提示词库"), 11.5f).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48f).toInt()
            minWidth = dp(44f).toInt()
            setPadding(dp(8f).toInt(), 0, dp(8f).toInt(), 0)
            isFocusable = true
        }
        // 新建入口与另两面板统一（QA UI-06）：关掉本面板进新建编辑。
        val newRecipe = label(recipeCopy("＋ 新建"), 11.5f).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48f).toInt()
            minWidth = dp(44f).toInt()
            setPadding(dp(8f).toInt(), 0, dp(8f).toInt(), 0)
            isFocusable = true
        }
        ui.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(recipeSearch, LinearLayout.LayoutParams(0, -2, 1f))
            addView(newRecipe)
            addView(refreshPack)
        }, LinearLayout.LayoutParams(-1, -2))
        val scopeHint = label(recipeCopy("只搜当前分类；已关闭的分类和作者不会出现在「全部」里，可在设置里开启"), 10.5f, true)
            .apply { visibility = View.GONE }
        ui.addView(scopeHint)
        val recipeCount = label("", 10.5f, true)
        ui.addView(recipeCount)
        val tabs = LinearLayout(this)
        val tabScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }
        ui.addView(tabScroll)
        val detailTabs = LinearLayout(this)
        val detailScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(detailTabs)
        }
        ui.addView(detailScroll)
        val recommendationAvailable = source.scheme == "content" &&
            framePrefs.getBoolean("moon_director_photo_suggestions", false)
        val recommendation = androidx.appcompat.widget.AppCompatButton(this).apply {
            text = recipeCopy("看图推荐")
            isAllCaps = false
            minHeight = dp(48f).toInt()
        }
        val recommendationStatus = label("", 12f, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val recommendationTiles = LinearLayout(this)
        val recommendationScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(recommendationTiles)
        }
        ui.addView(recommendation, LinearLayout.LayoutParams(-1, -2))
        ui.addView(recommendationStatus, LinearLayout.LayoutParams(-1, -2))
        ui.addView(recommendationScroll, LinearLayout.LayoutParams(-1, -2))
        val cards = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MainActivity)
        }
        ui.addView(cards, LinearLayout.LayoutParams(-1, 0)) // 高度由 renderRecipes 按条数定
        val empty = label(recipeCopy("还没有收藏 · 点方案右侧星标或长按即可收藏"),12f,true).apply {
            gravity = Gravity.CENTER
            setPadding(0,dp(16f).toInt(),0,dp(16f).toInt())
        }
        ui.addView(empty)
        val note = label("", 12f, true).apply { setPadding(0, dp(6f).toInt(), 0, dp(6f).toInt()) }
        ui.addView(note)
        // 双格/单格只在确认双格方案时出现（Otto 2026-12-23），列表区不常驻。
        MoonDiptych.load(this)
        val diptychSwitch = MoonDiptychSwitch(this, getColor(R.color.chrome_fg),
            getColor(R.color.chrome_bg), getColor(R.color.muted_white)) {}.apply {
            refresh(true)
            visibility = View.GONE
        }
        ui.addView(diptychSwitch, LinearLayout.LayoutParams(-1, -2))
        val viewPrompt = label(recipeCopy("查看提示词"), 12.5f).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48f).toInt()
            isFocusable = true
            visibility = View.GONE
        }
        ui.addView(viewPrompt, LinearLayout.LayoutParams(-1, -2))
        val cloudQuota = androidx.appcompat.widget.AppCompatButton(this).apply {
            text = recipeCopy("看额度")
            isAllCaps = false
            minHeight = dp(48f).toInt()
            visibility = View.GONE
        }
        ui.addView(cloudQuota, LinearLayout.LayoutParams(-1, -2))
        val submit = androidx.appcompat.widget.AppCompatButton(this).apply { isAllCaps = false; minHeight = dp(48f).toInt() }
        ui.addView(submit, LinearLayout.LayoutParams(-1, -2))
        val backToList = androidx.appcompat.widget.AppCompatButton(this).apply {
            text = recipeCopy("返回选方案")
            isAllCaps = false
            minHeight = dp(48f).toInt()
        }
        ui.addView(backToList, LinearLayout.LayoutParams(-1, -2))
        val newTask = label(recipeCopy("另一次冲洗"), 13f).apply { gravity = Gravity.CENTER; minHeight = dp(48f).toInt() }
        ui.addView(newTask, LinearLayout.LayoutParams(-1, -2))
        val scroller = android.widget.ScrollView(this).apply { addView(ui) }
        val sheet = AlertDialog.Builder(this).setView(scroller).create()
        var subjectTag = ""
        // 1.5.30 导入链路卡顿主因：此前开面板前对全部 tab 逐个
        // browseRecipes(800条) 全量扫描（相机配方库 1.5.26 已缓存，导入
        // 面板没跟上）。改为只算当前分类且结果缓存；preset 深链直接进
        // 所选方案，不再为找它所属分类扫全部 tab。
        val panelStartedAt = SystemClock.elapsedRealtime()
        val startingCategory: String? = null
        val suppliedCategory = "所选方案"
        val selectableTabs: Map<String, List<GradePreset>> =
            if (preset != null) mapOf(suppliedCategory to listOf(preset)) else emptyMap()
        // 三面板默认页签统一「全部」（QA UI-06），深链才进所选方案。
        var currentCategory = startingCategory ?: when {
            preset != null -> suppliedCategory
            else -> "全部"
        }
        var visibleCacheKey: String? = null
        var visibleCache: List<GradePreset>? = null
        fun computeVisibleRecipes(query: String): List<GradePreset> {
            if (currentCategory == suppliedCategory) return selectableTabs[currentCategory].orEmpty()
                .filter { MoonRecipePresentation.search(this, archive, it, currentCategory, "", query) }
            // 分类最多两级（Otto 2026-12-23）：非双格大类合并全部细分类，
            // 双格按作者选；不再有标签第三层。
            val top = MoonRecipeSubjects.topOf(currentCategory)
            val merged = if (top !in listOf(mine, "全部", "收藏", "双格"))
                MoonRecipeSubjects.childrenOf(top) else emptyList()
            val base = if (merged.size > 1) merged.flatMap {
                archive.browseRecipes(choices, it, "", "", favoriteIds)
            }.distinctBy { it.id }.sortedBy { archive.discoveryOrder(it) }
            else archive.browseRecipes(choices, merged.firstOrNull() ?: currentCategory, "", "", favoriteIds)
            return base.filter {
                MoonRecipePresentation.search(this, archive, it, currentCategory, "", query)
            }
        }
        fun visibleRecipes(): List<GradePreset> {
            val query = recipeSearch.text.toString().trim()
            val cacheKey = "$currentCategory|$query|${favoriteIds.hashCode()}|" +
                "${System.identityHashCode(choices)}|${System.identityHashCode(archive)}|" +
                "${MoonRecipeSubjects.enabledGroups.hashCode()}"
            visibleCache?.takeIf { visibleCacheKey == cacheKey }?.let { return it }
            val computed = computeVisibleRecipes(query)
            visibleCacheKey = cacheKey; visibleCache = computed
            return computed
        }
        var busy = false
        var confirming = false
        var sourceReadable = false
        var confirmationRevision: String? = null
        var scrollBeforeConfirmation = 0
        fun refreshAction() {
            // 一次取任务列表（此前 activeJob/pausedJob 各 generationStore.list() 一遍）
            val jobs = matchingJobs()
            val existingJob = jobs.firstOrNull { it.status != GenerationStatus.PAUSED }
            val paused = jobs.firstOrNull { it.status == GenerationStatus.PAUSED }
            val selecting = pending == null && !confirming
            reviewPaused.visibility = if (paused != null && !confirming) View.VISIBLE else View.GONE
            reviewPaused.isEnabled = !busy
            val visible = if (selecting) View.VISIBLE else View.GONE
            sheetHeading.text = when {
                confirming && provider != null -> recipeCopy("确认生成新版本")
                confirming && external -> recipeCopy("确认发送照片副本")
                pending != null -> recipeCopy("AI 冲洗")
                else -> recipeCopy("选冲洗方案")
            }
            recipeSearch.visibility = visible
            tabScroll.visibility = visible
            cards.visibility = visible
            recommendation.visibility = if (selecting && recommendationAvailable) View.VISIBLE else View.GONE
            recommendationStatus.visibility = if (selecting && recommendationAvailable && recommendationStatus.text.isNotEmpty()) View.VISIBLE else View.GONE
            recommendationScroll.visibility = if (selecting && recommendationAvailable && recommendationTiles.childCount > 0) View.VISIBLE else View.GONE
            backToList.visibility = if (confirming) View.VISIBLE else View.GONE
            backToList.isEnabled = !busy
            crop.contentDescription = if (sourceReadable) target else getString(R.string.moon_recipe_unreadable, target)
            detailScroll.visibility = if (selecting &&
                MoonRecipeSubjects.topOf(currentCategory) == "双格" &&
                MoonRecipeSubjects.childrenOf("双格").size > 1) View.VISIBLE else View.GONE
            val chosenPreset = chosen
            diptychSwitch.visibility = if (confirming && chosenPreset != null &&
                MoonDiptych.isDiptychEntry(archive.find(chosenPreset.id)?.section, chosenPreset.recipe.direction) &&
                MoonDiptych.supports(chosenPreset.recipe.direction)) View.VISIBLE else View.GONE
            if (diptychSwitch.visibility == View.VISIBLE) diptychSwitch.refresh(true)
            viewPrompt.visibility = if (confirming && chosenPreset != null) View.VISIBLE else View.GONE
            empty.visibility = if (selecting && visibleRecipes().isEmpty()) View.VISIBLE else View.GONE
            scopeHint.visibility = if (selecting && recipeSearch.text.isNotBlank()) View.VISIBLE else View.GONE
            recipeCount.text = if (selecting) getString(R.string.moon_recipe_group_count,
                recipeCopy(MoonRecipeSubjects.topOf(currentCategory)), visibleRecipes().size) else ""
            recipeCount.visibility = if (selecting) View.VISIBLE else View.GONE
            val orphanFavorites = favoriteIds.count { id -> choices.none { it.id == id } }
            empty.text = when {
                recipeSearch.text.isNotBlank() -> recipeCopy("当前分类里没有匹配方案，切到「全部」再搜一次")
                currentCategory == "收藏" && orphanFavorites > 0 ->
                    recipeCopy("收藏的方案暂时不在库里（作者包未下载或方案已下架），开启作者或刷新提示词库后会回来")
                currentCategory == "收藏" -> recipeCopy("还没有收藏 · 点方案右侧星标或长按即可收藏")
                currentCategory == mine -> recipeCopy("还没有保存的提示词 · 点「＋ 新建」添加")
                else -> recipeCopy("这个分类还没有方案")
            }
            newTask.visibility = if (!confirming && (existingJob != null || pending != null)) View.VISIBLE else View.GONE
            submit.text = when {
                pending != null -> recipeCopy("导入成片")
                provider != null -> recipeCopy("确认生成")
                external -> recipeCopy("选择外部应用")
                else -> recipeCopy("设置 AI 服务")
            }
            newTask.text = if (pending != null) recipeCopy("返回选方案，可重新发送") else recipeCopy("查看冲洗队列")
            submit.visibility = if (!selecting || (provider == null && !external)) View.VISIBLE else View.GONE
            submit.isEnabled = !busy && when {
                pending != null -> true
                provider == null && !external -> true
                else -> confirming && chosen != null && sourceReadable
            }
            note.text = when {
                existingJob != null && !confirming -> recipeCopy("这张已有冲洗任务，可再选其他方案排队；同方案不会重复提交。")
                pending != null -> recipeCopy("这里只保存了冲洗草稿，无法确认照片已发送。已有成片可导入；没发出可返回选方案。")
                confirming && !sourceReadable -> recipeCopy("照片暂不可读，未发送。")
                confirming && provider != null && MoonCloud.enabled(this@MainActivity) ->
                    getString(R.string.moon_official_note,
                        MoonI18n.tr(this@MainActivity, MoonCloud.model(this@MainActivity).label),
                        MoonCloud.resolution(this@MainActivity),
                        MoonCloud.pointsFor(this@MainActivity),
                        MoonCloud.cachedPoints(this@MainActivity)?.let {
                            getString(R.string.moon_official_balance, it)
                        } ?: "") +
                        if (paused != null) "\n" + getString(R.string.moon_photo_develop_new_charge) else ""
                confirming && provider != null -> getString(R.string.moon_recipe_notes_cost, provider.displayName) +
                    if (paused != null) "\n" + getString(R.string.moon_photo_develop_new_charge) else ""
                confirming && external -> recipeCopy("确认后选择接收应用。发送不含定位信息的照片副本，在接收应用内启动生成。")
                provider == null && !external -> recipeCopy("没有可用的图生图服务，仍可浏览方案；不会发送照片。")
                else -> ""
            }
            cloudQuota.visibility = if (confirming && provider != null && MoonCloud.enabled(this@MainActivity)) View.VISIBLE else View.GONE
            info.text = existingJob?.let { "$target\n${it.status.label(this)} · ${jobTitle(it)}" }
                ?: pending?.let { "$target\n" + getString(R.string.moon_recipe_external, it.title) }
                ?: chosen?.takeIf { confirming }?.let {
                    val title = "$target\n" + getString(R.string.moon_recipe_title_format, recipeTitle(it, archive))
                    MoonRecipePresentation.summary(this, it)?.let { summary -> "$title\n$summary" } ?: title
                } ?: paused?.let { "$target\n${it.status.label(this)} · ${jobTitle(it)}" } ?: target
        }
        fun showConfirmation(recipe: GradePreset) {
            if (busy || confirming || !sheet.isShowing || !samePhoto() || pending != null) return
            chosen = recipe
            confirming = true
            confirmationRevision = provider?.let(::imageConfigRevision)
            scrollBeforeConfirmation = scroller.scrollY
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(recipeSearch.windowToken, 0)
            recipeSearch.clearFocus()
            refreshAction()
            scroller.scrollTo(0, 0)
        }
        fun restoreList() {
            if (busy || !confirming) return
            confirming = false
            chosen = null
            confirmationRevision = null
            refreshAction()
            scroller.post { if (!confirming && sheet.isShowing) scroller.scrollTo(0, scrollBeforeConfirmation) }
        }
        fun askForRecommendations() {
            if (!recommendationAvailable || confirming || busy || !samePhoto()) return
            fun current(): Boolean = isAppResumed && sheet.isShowing && !confirming && samePhoto()
            MoonDirectorVisionRecommendations.confirm(this, source,
                choices.filter(archive::isDiscoveryCandidate), imageProfiles, isCurrent = ::current,
                onFailure = { reason ->
                    if (current()) {
                        recommendationTiles.removeAllViews()
                        recommendationStatus.text = reason
                        refreshAction()
                    }
                }
            ) { results ->
                if (current()) {
                    recommendationTiles.removeAllViews()
                    recommendationStatus.text = if (results.isEmpty()) recipeCopy("没有有把握的推荐，可以直接选方案。")
                        else recipeCopy("按本次用图推荐 · 缩略图为方案示意")
                    results.forEach { result ->
                        val tile = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            val pad = dp(8f).toInt()
                            setPadding(pad, pad, pad, pad)
                            setBackgroundColor(getColor(R.color.surface_container_high))
                            isFocusable = true
                            contentDescription = "${recipeTitle(result.preset, archive)}，${result.reason}"
                            val art = ImageView(this@MainActivity).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }
                            if (bindRecipePreview(art, result.preset) ||
                                MoonRecipeCoverFallback.bind(this@MainActivity, art, result.preset.id,
                                    archive.find(result.preset)?.localizedCoverUrl(this@MainActivity)?.takeIf { it.isNotBlank() } ?: result.preset.localizedCoverUrl(this@MainActivity)))
                                addView(art, LinearLayout.LayoutParams(dp(64f).toInt(), dp(64f).toInt())
                                    .apply { marginEnd = dp(10f).toInt() })
                            addView(LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.VERTICAL
                                addView(label(recipeTitle(result.preset, archive), 14f).apply {
                                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                                })
                                addView(label(result.reason, 12f, true).apply {
                                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                                })
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                            setOnClickListener { showConfirmation(result.preset) }
                        }
                        recommendationTiles.addView(tile, LinearLayout.LayoutParams(dp(248f).toInt(), -2)
                            .apply { marginEnd = dp(8f).toInt() })
                    }
                    refreshAction()
                }
            }
        }
        class RecipeCard(root: LinearLayout, val art: ImageView, val name: TextView,
                         val details: TextView, val summary: TextView, val marker: TextView,
                         val star: TextView) :
            androidx.recyclerview.widget.RecyclerView.ViewHolder(root)
        fun renderRecipes() {
            val renderStartedAt = SystemClock.elapsedRealtime()
            val rows = visibleRecipes()
            val selectedId = gradePresets.selectedOrNull()?.id ?: ""
            Log.i("MoonPerf", "import recipe render rows=${rows.size} ${SystemClock.elapsedRealtime() - renderStartedAt}ms")
            cards.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<RecipeCard>() {
                override fun getItemCount() = rows.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecipeCard {
                    // 与相机上滑同一左图右文（Otto 2026-12-23）：80dp 图 +
                    // 标题单行/标签/摘要两行，行高约 92dp。
                    val art = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    val name = label("", 14.5f).apply {
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    val details = label("", 10.5f, true).apply {
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    val summary = label("", 11.5f, true).apply {
                        maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    val marker = label("", 11.5f)
                    val star = label("", 19f).apply {
                        gravity = Gravity.CENTER
                        minWidth = dp(48f).toInt(); minHeight = dp(48f).toInt()
                        isClickable = true; isFocusable = true
                    }
                    val card = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        isFocusable = true
                        setPadding(dp(4f).toInt(), dp(6f).toInt(), dp(4f).toInt(), dp(6f).toInt())
                        layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, dp(92f).toInt())
                        addView(art, LinearLayout.LayoutParams(dp(80f).toInt(), dp(80f).toInt()))
                        addView(LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(10f).toInt(), 0, dp(2f).toInt(), 0)
                            addView(name)
                            addView(details, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2f).toInt() })
                            addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3f).toInt() })
                            addView(marker, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3f).toInt() })
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(star, LinearLayout.LayoutParams(dp(48f).toInt(), dp(48f).toInt()))
                    }
                    return RecipeCard(card, art, name, details, summary, marker, star)
                }
                override fun onBindViewHolder(holder: RecipeCard, position: Int) {
                    val item = rows[position]
                    holder.art.background = MoonCoverPlaceholder(this@MainActivity)
                    val baseDetails = archive.discoveryTags(item, currentCategory)
                        .map { recipeCopy(it) }.joinToString(" · ")
                        .ifBlank { MoonRecipePresentation.categoryLabel(this@MainActivity, item.recipe.category) }
                    fun suffix(state: String) {
                        if ((holder.art.tag as? String)?.startsWith(item.id + "|") == true) holder.details.text =
                            baseDetails + recipeCopy(state)
                    }
                    val coverState = when {
                        bindRecipePreview(holder.art, item) -> " · 效果示意"
                        MoonRecipeCoverFallback.bind(this@MainActivity, holder.art, item.id,
                            archive.find(item)?.localizedCoverUrl(this@MainActivity)?.takeIf { it.isNotBlank() } ?: item.localizedCoverUrl(this@MainActivity)) { ok ->
                            suffix(if (ok) " · 效果示意" else " · 无参考图")
                        } -> " · 参考图加载中"
                        else -> " · 无参考图"
                    }
                    holder.art.contentDescription = getString(R.string.moon_future_cover, recipeTitle(item, archive))
                    holder.name.text = recipeTitle(item, archive)
                    holder.details.text = baseDetails + recipeCopy(coverState)
                    holder.summary.text = MoonRecipePresentation.summary(this@MainActivity, item) ?: ""
                    holder.summary.visibility = if (holder.summary.text.isEmpty()) View.GONE else View.VISIBLE
                    holder.marker.text = listOfNotNull(
                        recipeCopy("当前默认").takeIf { item.id == selectedId },
                        recipeCopy("★ 已收藏").takeIf { item.id in favoriteIds }
                    ).joinToString(" · ")
                    holder.marker.visibility = if (holder.marker.text.isEmpty()) View.GONE else View.VISIBLE
                    holder.itemView.setOnClickListener { showConfirmation(item) }
                    fun toggleStar() {
                        val next = favoriteIds.toMutableSet()
                        val enable = if (!next.remove(item.id)) next.add(item.id) else false
                        if (gradePresets.setFavorites(next)) {
                            favoriteIds = next
                            refreshAction()
                            renderRecipes()
                            showMoonNotice(if (enable) recipeCopy("已收藏") else recipeCopy("已取消收藏"))
                        }
                    }
                    // 可见星标与长按同一入口（QA UI-06/UI-12）。
                    holder.star.text = if (item.id in favoriteIds) "★" else "☆"
                    holder.star.alpha = if (item.id in favoriteIds) 1f else .55f
                    holder.star.contentDescription =
                        recipeCopy(if (item.id in favoriteIds) "取消收藏：" else "收藏：") +
                            recipeTitle(item, archive)
                    holder.star.setOnClickListener { toggleStar() }
                    holder.itemView.setOnLongClickListener { toggleStar(); true }
                }
            }
            // 卡片区高度随条数（QA UI-03）：1-3 条不再留半截空块，最多 4 行滚动。
            cards.layoutParams = cards.layoutParams.apply {
                height = if (rows.isEmpty()) 0 else dp((rows.size.coerceAtMost(4) * 92).toFloat()).toInt()
            }
        }
        fun refreshRecipeSelection() {
            val selected = chosen
            if (selected != null && visibleRecipes().none { it.id == selected.id }) chosen = null
            refreshAction()
            renderRecipes()
        }
        fun renderTabs() {
            fun addTab(row: LinearLayout, name: String, selected: Boolean, change: () -> Unit) {
                row.addView(label(recipeCopy(name), 13f, !selected).apply {
                    gravity = Gravity.CENTER; isSelected = selected
                    setPadding(dp(12f).toInt(), 0, dp(12f).toInt(), 0)
                    if (selected) setBackgroundColor(getColor(R.color.surface_container_high))
                    setOnClickListener { if (!busy) change() }
                }, LinearLayout.LayoutParams(-2, dp(44f).toInt()))
            }
            // 两级封顶：第一行大类，第二行只有双格时出现（作者代码）。
            tabs.removeAllViews()
            val tops = (if (preset != null && startingCategory == null)
                listOf(suppliedCategory) else emptyList()) +
                MoonRecipeSubjects.topTabs().filter { top ->
                    top in listOf(mine, "全部", "收藏") ||
                        MoonRecipeSubjects.childrenOf(top).isNotEmpty()
                }
            tops.forEach { top ->
                val selected = if (top == suppliedCategory) currentCategory == suppliedCategory
                    else MoonRecipeSubjects.topOf(currentCategory) == top
                addTab(tabs, top, selected) {
                    val target = if (top == suppliedCategory) suppliedCategory
                        else MoonRecipeSubjects.childrenOf(top).firstOrNull() ?: top
                    if (target != currentCategory) {
                        currentCategory = target
                        subjectTag = ""
                        renderTabs(); refreshRecipeSelection()
                    }
                }
            }
            val activeTab = tops.indexOfFirst { top ->
                if (top == suppliedCategory) currentCategory == suppliedCategory
                else MoonRecipeSubjects.topOf(currentCategory) == top
            }.takeIf { it >= 0 }?.let(tabs::getChildAt)
            tabScroll.post {
                if (activeTab != null && activeTab.parent === tabs) {
                    if (activeTab.left < tabScroll.scrollX) tabScroll.smoothScrollTo(activeTab.left, 0)
                    else if (activeTab.right > tabScroll.scrollX + tabScroll.width)
                        tabScroll.smoothScrollTo(activeTab.right - tabScroll.width, 0)
                }
            }
            detailTabs.removeAllViews()
            val authors = if (MoonRecipeSubjects.topOf(currentCategory) == "双格")
                MoonRecipeSubjects.childrenOf("双格") else emptyList()
            if (authors.size > 1) {
                authors.forEach { author ->
                    addTab(detailTabs, if (author == "双格") "全部" else author,
                        currentCategory == author) {
                        if (currentCategory != author) {
                            currentCategory = author
                            subjectTag = ""
                            renderTabs(); refreshRecipeSelection()
                        }
                    }
                }
            }
        }
        var searchDebounce: Runnable? = null
        recipeSearch.doAfterTextChanged {
            // 与相机配方库一致 180ms 防抖：逐字全量过滤 800 条是输入卡顿源。
            searchDebounce?.let(recipeSearch::removeCallbacks)
            val task = Runnable { if (!busy && !confirming && sheet.isShowing) refreshRecipeSelection() }
            searchDebounce = task
            recipeSearch.postDelayed(task, 180)
        }
        newRecipe.setOnClickListener {
            if (!busy && !confirming) {
                sheet.dismiss()
                gradeDialogs.quickInput(gradePresets.selectedOrNull()?.id ?: "") { refreshGradeLabels() }
            }
        }
        refreshPack.setOnClickListener {
            refreshPack.isEnabled = false
            refreshPack.text = recipeCopy("刷新中…")
            MoonDirectorGuidePack.fetch(this)
            MoonPromptPack.fetch(this) { result ->
                refreshPack.isEnabled = true
                refreshPack.text = recipeCopy("刷新提示词库")
                when (result) {
                    is MoonPromptPack.FetchResult.Updated -> {
                        choices = gradePresets.all()
                        archive = gradePresets.archive
                        favoriteIds = gradePresets.favoriteIds()
                        // 当前分类被包更新删掉/作者被关时回退，不落空列表。
                        if (currentCategory != suppliedCategory &&
                            currentCategory !in MoonRecipeSubjects.browseTabs()) {
                            currentCategory = if (MoonRecipeSubjects.childrenOf("双格").isNotEmpty() &&
                                MoonRecipeSubjects.isAuthorCode(currentCategory)) "双格" else "全部"
                        }
                        renderTabs(); refreshRecipeSelection()
                        showMoonNotice(getString(R.string.moon_recipe_updated, result.version))
                    }
                    is MoonPromptPack.FetchResult.UpToDate ->
                        showMoonNotice(getString(R.string.moon_recipe_latest, result.version))
                    MoonPromptPack.FetchResult.Failed ->
                        showMoonNotice(recipeCopy("网络失败，继续用本地提示词库"))
                }
            }
        }
        viewPrompt.setOnClickListener {
            val item = chosen ?: return@setOnClickListener
            val cover = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = recipeCopy("参考图")
            }
            cover.background = MoonCoverPlaceholder(this)
            var coverView: ImageView? = null
            val hasCover = bindRecipePreview(cover, item) ||
                MoonRecipeCoverFallback.bind(this, cover, item.id, archive.find(item)?.localizedCoverUrl(this)?.takeIf { it.isNotBlank() } ?: item.localizedCoverUrl(this)) { ok ->
                    if (!ok) coverView?.visibility = View.GONE
                }
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f).toInt(), dp(8f).toInt(), dp(16f).toInt(), dp(8f).toInt())
                if (hasCover) { coverView = cover; addView(cover, LinearLayout.LayoutParams(-1, dp(320f).toInt())) }
                // 弹窗恒深色底，正文浅色（QA UI-03）。
                addView(label(MoonRecipePresentation.promptDetail(this@MainActivity, item), 13f)
                    .apply {
                        setTextColor(0xffe8e8ec.toInt())
                        setPadding(0, dp(10f).toInt(), 0, 0)
                    })
            }
            AlertDialog.Builder(this)
                .setTitle(recipeTitle(item, archive))
                .setView(android.widget.ScrollView(this).apply { addView(content) })
                .setPositiveButton(recipeCopy("返回"), null)
                .showMoonConfirmation(this)
        }
        recommendation.setOnClickListener { askForRecommendations() }
        backToList.setOnClickListener { restoreList() }
        sheet.onBackPressedDispatcher.addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!busy) {
                    if (confirming) restoreList() else sheet.dismiss()
                }
            }
        })
        close.setOnClickListener { if (!busy) sheet.dismiss() }
        newTask.setOnClickListener {
            if (busy) return@setOnClickListener
            if (pending != null) { pending = null; refreshAction(); renderTabs(); renderRecipes() }
            else { sheet.dismiss(); showQueueOverview() }
        }
        cloudQuota.setOnClickListener {
            sheet.dismiss()
            showSettings(firstRun = false)
            settingsUi.show(MoonSettingsPanel.Page.CLOUD)
        }
        reviewPaused.setOnClickListener {
            if (busy || !sheet.isShowing) return@setOnClickListener
            val paused = pausedJob()
            if (paused == null) refreshAction() else showPausedJob(paused) {
                if (sheet.isShowing) refreshAction()
            }
        }
        submit.setOnClickListener {
            if (busy || !samePhoto()) return@setOnClickListener
            val draft = pending
            if (draft != null) {
                externalArchiveInput = source
                runCatching {
                    externalArchiveLauncher.launch(Intent(this, AgentArchiveActivity::class.java).setAction(AgentArchiveActivity.ACTION_PICK)
                        .putExtra("moon_target_draft", draft.id))
                }.onSuccess { sheet.dismiss() }.onFailure {
                    externalArchiveInput = null
                    note.text = MoonI18n.tr(this, "无法打开导入器；照片未改动。")
                }
            } else if (provider == null && !external) {
                sheet.dismiss(); showSettings(firstRun = false); settingsUi.show(MoonSettingsPanel.Page.SERVICE)
            } else {
                if (!confirming || !sourceReadable) return@setOnClickListener
                val recipe = chosen ?: return@setOnClickListener
                val resolved = GradePresetStore.resolve(recipe, photoLook)
                if (provider != null) {
                    val revision = confirmationRevision ?: return@setOnClickListener
                    confirmOnlineVersion(source, project, provider, resolved, recipe.id,
                        confirmedRevision = revision) { sheet.dismiss() }
                } else {
                    if (selectedImageProvider() != ImageProvider.LOCAL) {
                        note.text = MoonI18n.tr(this, "冲洗服务已变化，请重新打开。照片未发送。")
                        return@setOnClickListener
                    }
                    busy = true; refreshAction(); note.text = MoonI18n.tr(this, "正在准备照片副本…")
                    galleryExecutor.execute {
                        val request = handoff.forSource(source, resolved, coverId(recipe)).copy(project = project)
                        val result = runCatching { handoff.prepareShare(request) }
                        runOnUiThread {
                            if (!sheet.isShowing || !samePhoto()) return@runOnUiThread
                            busy = false; refreshAction()
                            if (selectedImageProvider() != ImageProvider.LOCAL) {
                                note.text = MoonI18n.tr(this, "冲洗服务已变化，请重新打开。照片未发送。")
                                return@runOnUiThread
                            }
                            result.fold(onSuccess = { share ->
                                runCatching {
                                    handoff.remember(request)
                                    startActivity(Intent.createChooser(share, "选择接收照片与配方的应用"))
                                }.onSuccess { sheet.dismiss() }
                                    .onFailure {
                                        handoff.forget(request.id)
                                        note.text = MoonI18n.tr(this, "无法打开外部应用，照片未发送。")
                                    }
                            }, onFailure = { note.text = MoonI18n.tr(this, "无法读取当前照片副本，照片未发送。") })
                        }
                    }
                }
            }
        }
        sheet.setOnDismissListener { previews.clear(crop) }
        sheet.show()
        sheet.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        previews.show(crop, source, 240, true) { readable ->
            sourceReadable = readable
            refreshAction()
        }
        // 壳先出、内容下一帧填：点「AI冲洗」立即看到面板，不等配方扫描。
        Log.i("MoonPerf", "import recipe panel shell ${SystemClock.elapsedRealtime() - panelStartedAt}ms")
        scroller.post {
            if (!sheet.isShowing || isDestroyed) return@post
            renderTabs(); refreshAction(); renderRecipes()
            Log.i("MoonPerf", "import recipe panel filled ${SystemClock.elapsedRealtime() - panelStartedAt}ms")
            if (preset != null) showConfirmation(preset)
        }
    }

    private fun photoDevelopJobs(input: Uri, project: Uri): List<PendingGeneration> =
        generationStore.list().filter { job ->
            job.originalGalleryUri == project.toString() &&
                (job.inputUri ?: job.originalGalleryUri) == input.toString()
        }

    private fun confirmOnlineVersion(
        input: Uri, project: Uri, provider: ImageProvider, recipe: GradeRecipe, presetId: String?,
        confirmedRevision: String? = null, textEdit: Boolean = false,
        forceFastTier: Boolean = false, allowOverwrite: Boolean = true, onSent: () -> Unit
    ) {
        if (!allowOverwrite) {
            // 画面修复：结果另存新图，永不覆盖原图，不走覆盖授权。
            confirmOnlineVersionGranted(input, project, provider, recipe, presetId,
                confirmedRevision, textEdit, overwriteUri = null,
                forceFastTier = forceFastTier, onSent = onSent)
            return
        }
        // 修图覆盖原图：入队前先取得系统授权，拒绝则另存（不阻断冲洗）。
        withOverwriteConsent(listOf(input)) { granted ->
            confirmOnlineVersionGranted(input, project, provider, recipe, presetId,
                confirmedRevision, textEdit, overwriteUri = input.takeIf { it in granted },
                forceFastTier = forceFastTier, onSent = onSent)
        }
    }

    private fun confirmOnlineVersionGranted(
        input: Uri, project: Uri, provider: ImageProvider, recipe: GradeRecipe, presetId: String?,
        confirmedRevision: String? = null, textEdit: Boolean = false, overwriteUri: Uri? = null,
        forceFastTier: Boolean = false, onSent: () -> Unit
    ) {
        val prepareKey = "$input|$project|${presetId ?: recipe.title}|$textEdit"
        if (prepareKey in preparingManualKeys) {
            showMoonNotice(MoonI18n.tr(this, "这张正在加入队列，不用重复提交"), Toast.LENGTH_SHORT)
            return
        }
        if (editingProvider() != provider ||
            (confirmedRevision != null && imageConfigRevision(provider) != confirmedRevision)) {
            showError(MoonI18n.tr(this, "冲洗服务已变化"), "请重新打开编辑界面并核对发送目的地。照片未发送。")
            return
        }
        fun blockingJob() = photoDevelopJobs(input, project).firstOrNull { job ->
            blocksPhotoDevelopRequest(
                paused = job.status == GenerationStatus.PAUSED,
                previousPresetId = job.presetId,
                requestedPresetId = presetId?.let { id -> gradePresets.all().firstOrNull { it.id == id }?.let(::coverId) ?: id },
                previousRecipe = job.recipe?.let { "${it.category.name}:${it.title}" },
                requestedRecipe = "${recipe.category.name}:${recipe.title}",
                isTextEdit = textEdit || job.textEdit
            )
        }
        fun showBlock(job: PendingGeneration) {
            if (job.status == GenerationStatus.PAUSED) showPausedJob(job)
            else showError(MoonI18n.tr(this, "同方案已在冲洗中"), "这张的同方案任务还没完成，未重复提交；换个方案可以排队。")
        }
        blockingJob()?.let { showBlock(it); return }
        val quality = activeImageQuality(provider)
        val look = photoLook
        if (!budgetAllows(quality, provider)) {
            showError(MoonI18n.tr(this, "暂时无法启动冲洗"), "已达到本机冲洗限制或无法确认额度，照片未发送。")
            return
        }
        val expectedRevision = confirmedRevision ?: imageConfigRevision(provider)
        val canonicalCoverId = presetId?.let { id -> gradePresets.all().firstOrNull { it.id == id }?.let(::coverId) }
        onSent()
        preparingManualKeys += prepareKey
        preparingManualCount++
        val confirmStartedAt = SystemClock.elapsedRealtime()
        runCatching { importExecutor.execute {
            // 复用导入时已拷贝的 pending 文件，免第二次全量拷贝同一图。
            val reused = pendingImportCopy?.takeIf { it.first == input && it.second.isFile }
                ?.also { pendingImportCopy = null }?.second
            val copy = reused ?: runCatching { ImageUtils.copyUriToPending(this, input) }.getOrNull()
            Log.i("MoonPerf", "import confirm prep reused=${reused != null} ${SystemClock.elapsedRealtime() - confirmStartedAt}ms")
            runOnUiThread {
                preparingManualKeys -= prepareKey
                preparingManualCount = (preparingManualCount - 1).coerceAtLeast(0)
                if (isDestroyed || isFinishing) { copy?.delete(); return@runOnUiThread }
                if (copy == null) {
                    showError(MoonI18n.tr(this, "无法读取所选照片"), "原片没有改动，请重新打开照片再试。")
                } else if (blockingJob()?.let { showBlock(it); true } == true) {
                    copy.delete()
                } else if (enqueueEnhancement(copy, copy, look, quality, provider, recipe, project,
                        useCaptureTimeContext = false, expectedConfigRevision = expectedRevision, inputUri = input,
                        presetId = canonicalCoverId, textEdit = textEdit, overwriteUri = overwriteUri,
                        forceFastTier = forceFastTier)) {
                    presetId?.let(gradePresets::noteUsed)
                    refreshGenerationState()
                    val ahead = (pendingGenerations.count { it.status != GenerationStatus.PAUSED } - 1)
                        .coerceAtLeast(0)
                    showMoonNotice(
                        if (ahead > 0) "已加入冲洗队列，前面还有 $ahead 张" else "已加入冲洗队列",
                        Toast.LENGTH_SHORT)
                } else copy.delete()
            }
        } }.onFailure {
            preparingManualKeys -= prepareKey
            preparingManualCount = (preparingManualCount - 1).coerceAtLeast(0)
            showError(MoonI18n.tr(this, "无法准备照片"), "原片没有改动，请重试。")
        }
    }

    private fun applyViewerLocalFilm(restore: FilmDialogDraft? = null) {
        val selected = currentViewerItem() ?: return
        if (selected is ViewerItem.Pending) {
            if (selected.generation.status == GenerationStatus.PAUSED) showPausedJob(selected.generation)
            return
        }
        if (showingImportedOriginal || isViewerAiResult(selected)) return
        val shown = displayedPhotoUri ?: return
        val root = activeRollGroup()?.source?.let(Uri::parse) ?: shown
        withOverwriteConsent(listOf(shown)) { granted ->
            showLocalFilm(shown, filmExecutor, restore = restore, onDraftChanged = { activeFilmDraft = it },
                onClosed = { activeFilmDraft = null },
                overwriteUri = shown.takeIf { it in granted }) {
                activeFilmDraft = null
                if (root != shown && it != shown) importLinkStore.link(it, root)
                if (!isDestroyed) {
                    loadPhotoLibrary(preferredUri = it)
                    if (MoonSaveOptions.overwriteOnEdit(this))
                        showMoonNotice(if (it == shown) "已覆盖原图" else "覆盖未获授权，已另存副本", Toast.LENGTH_SHORT)
                }
            }
        }
    }

    private fun shareResult() {
        if (currentViewerItem() !is ViewerItem.Saved) return
        val uri = displayedPhotoUri ?: return
        playHaptic(HapticCue.TAP)
        galleryExecutor.execute {
            val outgoing = runCatching { AgentHandoff(this).preparePhotoShare(uri) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                outgoing.onSuccess {
                    runCatching { startActivity(Intent.createChooser(it, "分享不含定位的副本")) }
                        .onFailure { showError(MoonI18n.tr(this, "无法分享"), "没有可接收照片的应用。") }
                }
                    .onFailure { showError(MoonI18n.tr(this, "无法分享"), "无法读取当前版本。") }
            }
        }
    }



    // ---- 相册长按多选 + 批量删除 ----

    private fun albumLongPress(stableId: String): Boolean {
        if (timelineMedia != null || rollSelecting) return false
        val group = rollGroups().firstOrNull { g -> g.entries.any { it.value.stableId == stableId } }
            ?: return false
        playHaptic(HapticCue.CONFIRM)
        if (!albumSelecting) { albumSelecting = true; albumSelectedGroups.clear() }
        if (!albumSelectedGroups.remove(group.id)) albumSelectedGroups.add(group.id)
        timelineRecycler.notifySelectionChanged()
        refreshAlbumSelectBar()
        return true
    }

    private fun exitAlbumSelecting(refresh: Boolean = true) {
        if (!albumSelecting && !videoSelecting) {
            if (refresh) refreshAlbumSelectBar()
            return
        }
        albumSelecting = false
        albumSelectedGroups.clear()
        videoSelecting = false
        videoSelectedUris.clear()
        if (refresh) {
            timelineRecycler.notifySelectionChanged()
            videoGridAdapter?.notifyDataSetChanged()
            refreshAlbumSelectBar()
        }
    }

    private fun refreshAlbumSelectBar() {
        val bar = binding.albumSelectBar
        bar.visibility = if (albumSelecting || videoSelecting) View.VISIBLE else View.GONE
        if (bar.visibility != View.VISIBLE) return
        val count = if (videoSelecting) videoSelectedUris.size else albumSelectedGroups.size
        val total = if (videoSelecting) videoRows.size else visibleRollGroups().size
        binding.albumSelectCount.text =
            MoonI18n.tr(this, if (videoSelecting) "已选 $count 段" else "已选 $count 张")
        binding.albumSelectAll.text = MoonI18n.tr(this, if (count > 0 && count >= total) "取消全选" else "全选")
        binding.albumSelectDelete.isEnabled = count > 0
        binding.albumSelectDelete.alpha = if (count > 0) 1f else 0.4f
    }

    private fun toggleAlbumSelectAll() {
        playHaptic(HapticCue.SELECT)
        if (videoSelecting) {
            if (videoSelectedUris.size >= videoRows.size) videoSelectedUris.clear()
            else { videoSelectedUris.clear(); videoSelectedUris.addAll(videoRows.map { it.uri }) }
            videoGridAdapter?.notifyDataSetChanged()
        } else if (albumSelecting) {
            val all = visibleRollGroups().map { it.id }
            if (albumSelectedGroups.size >= all.size) albumSelectedGroups.clear()
            else { albumSelectedGroups.clear(); albumSelectedGroups.addAll(all) }
            timelineRecycler.notifySelectionChanged()
        }
        refreshAlbumSelectBar()
    }

    private fun confirmAlbumBatchDelete() {
        if (!albumSelecting || albumSelectedGroups.isEmpty()) return
        val groups = rollGroups().filter { it.id in albumSelectedGroups }
        val blocked = groups.filter { group -> group.entries.any { entry ->
            (entry.value as? ViewerItem.Pending)?.generation?.status?.let {
                it != GenerationStatus.QUEUED && it != GenerationStatus.PAUSED
            } == true
        } }
        val deletable = groups - blocked.toSet()
        val uris = deletable.flatMap { group -> group.entries.mapNotNull {
            (it.value as? ViewerItem.Saved)?.photo?.uri
        } }.distinct()
        val pendingJobs = deletable.flatMap { group -> group.entries.mapNotNull {
            (it.value as? ViewerItem.Pending)?.generation
        } }.distinctBy { it.id }
        val files = uris.size + pendingJobs.size
        val message = buildString {
            if (files != groups.size) append("含原片与冲洗版本，共 $files 个文件。")
            if (blocked.isNotEmpty()) append("${blocked.size} 张正在冲洗，先跳过。")
            append("删除后不可恢复。")
        }
        confirmBatchDelete("删除 ${groups.size} 张照片？", message, uris, "张") { deleted, _ ->
            var extraDeleted = 0
            var extraFailed = blocked.size
            pendingJobs.forEach { job ->
                if (deletePendingGeneration(job)) extraDeleted++ else extraFailed++
            }
            // 只清真正删掉的；失败的留在相册里，如实汇报。
            deleted.forEach { uri ->
                importLinkStore.remove(uri)
                recipeCovers.removePhoto(uri)
                sourceLinks = sourceLinks - uri.toString()
                resultDetails = resultDetails - uri.toString()
            }
            appPhotos.removeAll { it.uri in deleted }
            if (displayedPhotoUri in deleted) displayedPhotoUri = null
            if (viewingId != null && viewerItems().none { it.stableId == viewingId }) viewingId = null
            cachedRollGroups = null
            cachedProjection = null
            ++libraryRequest
            updateLibraryThumbnail()
            exitAlbumSelecting(refresh = false)
            refreshGenerationState()
            if (binding.rollTimelineOverlay.visibility == View.VISIBLE && timelineMedia == null)
                renderRollTimeline()
            extraDeleted to extraFailed
        }
    }

    private fun confirmVideoBatchDelete() {
        if (!videoSelecting || videoSelectedUris.isEmpty()) return
        val uris = videoSelectedUris.toList()
        confirmBatchDelete("删除 ${uris.size} 段录像？", "删除后不可恢复。", uris, "段") { _, _ ->
            exitAlbumSelecting(refresh = false)
            if (timelineMedia == "video") showVideoRoll()
            0 to 0
        }
    }

    /**
     * 通用批量删除：先确认张数，再删。本 App 创建的直接删，非本 App 的
     * 一次系统授权删全部；结果如实汇报，onDone 返回额外成功/失败数
     * （待处理任务、跳过项等）并入总数。
     */
    private fun confirmBatchDelete(
        title: String, message: String, uris: List<Uri>, noun: String,
        onDone: (Set<Uri>, Int) -> Pair<Int, Int>
    ) {
        if (pendingBatchDelete != null) {
            showMoonNotice(MoonI18n.tr(this, "已有删除授权请求进行中，稍等一下"), Toast.LENGTH_SHORT)
            return
        }
        playHaptic(HapticCue.SELECT)
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton(MoonI18n.tr(this, "取消"), null)
            .setPositiveButton(MoonI18n.tr(this, "删除")) { _, _ ->
                if (uris.isEmpty()) {
                    finishBatchDelete(emptySet(), 0, noun, onDone, cancelled = false)
                    return@setPositiveButton
                }
                galleryExecutor.execute {
                    val result = GallerySaver.deleteBatchWithConsent(this, uris)
                    runOnUiThread {
                        val sender = result.sender
                        if (sender == null) {
                            finishBatchDelete(result.deleted, result.failed.size, noun, onDone,
                                cancelled = false)
                        } else {
                            pendingBatchDelete = PendingBatchDelete(result.needsConsent,
                                result.deleted, result.failed.size, noun, onDone)
                            runCatching {
                                batchDeleteConsentLauncher.launch(
                                    androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                            }.onFailure {
                                pendingBatchDelete = null
                                finishBatchDelete(result.deleted,
                                    result.failed.size + result.needsConsent.size, noun, onDone,
                                    cancelled = false)
                            }
                        }
                    }
                }
            }
            .showMoonConfirmation(this, destructive = true, forceModern = settingsOpen)
    }

    private fun finishBatchDelete(
        deleted: Set<Uri>, failed: Int, noun: String,
        onDone: (Set<Uri>, Int) -> Pair<Int, Int>, cancelled: Boolean
    ) {
        if (isDestroyed || isFinishing) return
        val extra = onDone(deleted, failed)
        val done = deleted.size + extra.first
        val missed = failed + extra.second
        when {
            cancelled && done == 0 -> {
                playHaptic(HapticCue.REJECT)
                showMoonNotice(MoonI18n.tr(this, "未删除，取消了系统授权，原文件还在。"), Toast.LENGTH_LONG)
            }
            missed == 0 -> {
                playHaptic(HapticCue.CONFIRM)
                showMoonNotice(MoonI18n.tr(this, "已删除 $done $noun"), Toast.LENGTH_SHORT)
            }
            done == 0 -> {
                playHaptic(HapticCue.REJECT)
                showMoonNotice(MoonI18n.tr(this, "$missed ${noun}没删掉，可在系统相册里删除。"), Toast.LENGTH_LONG)
            }
            else -> {
                playHaptic(HapticCue.CONFIRM)
                showMoonNotice(MoonI18n.tr(this, "已删除 $done $noun，$missed ${noun}没删掉"), Toast.LENGTH_LONG)
            }
        }
    }

    private fun confirmDeleteCurrentPhoto() {
        playHaptic(HapticCue.SELECT)
        when (val item = currentViewerItem()) {
            is ViewerItem.Saved -> AlertDialog.Builder(this)
                .setTitle(MoonI18n.tr(this, "删除这张照片？"))
                .setMessage(MoonI18n.tr(this, "此照片将从手机永久删除。"))
                .setNegativeButton(MoonI18n.tr(this, "取消"), null)
                .setPositiveButton(MoonI18n.tr(this, "删除")) { _, _ -> deletePhoto(item.photo) }
                .showMoonConfirmation(this, destructive = true, forceModern = settingsOpen)
            is ViewerItem.Pending -> AlertDialog.Builder(this)
                .setTitle(MoonI18n.tr(this, "删除这张待处理照片？"))
                .setMessage(MoonI18n.tr(this, "将取消冲洗并删除临时文件。"))
                .setNegativeButton(MoonI18n.tr(this, "取消"), null)
                .setPositiveButton(MoonI18n.tr(this, "删除")) { _, _ -> deletePendingGeneration(item.generation) }
                .showMoonConfirmation(this, destructive = true, forceModern = settingsOpen)
            null -> Unit
        }
    }

    private fun deletePendingGeneration(job: PendingGeneration, queuedOnly: Boolean = false): Boolean {
        val removed = generationStore.removeIfStatus(job.id,
            if (queuedOnly) GenerationStatus.QUEUED else GenerationStatus.PAUSED) ?: return false
        playHaptic(HapticCue.CONFIRM)
        budgetStore.release(removed, status = if (queuedOnly) "cancelled" else "discarded_paused")
        File(removed.sourcePath).delete()
        if (removed.previewPath != removed.sourcePath) File(removed.previewPath).delete()
        removed.resultPath?.let { File(it).delete() }
        refreshGenerationState()
        return true
    }

    private fun deletePhoto(photo: GallerySaver.SavedPhoto, afterConsent: Boolean = false) {
        val groupBefore = activeRollGroup()
        ++libraryRequest // Invalidate any query captured before deletion.
        galleryExecutor.execute {
            val result = GallerySaver.deleteWithConsent(this, photo.uri)
            runOnUiThread {
                when (result) {
                    is GallerySaver.DeleteResult.NeedsConsent -> {
                        if (afterConsent) {
                            showError(MoonI18n.tr(this, "删除失败"), "已授权但系统仍未删除这张照片，可在系统相册里删除。")
                            return@runOnUiThread
                        }
                        pendingDeletePhoto = photo
                        runCatching {
                            deleteConsentLauncher.launch(
                                androidx.activity.result.IntentSenderRequest.Builder(result.sender).build())
                        }.onFailure {
                            pendingDeletePhoto = null
                            showError(MoonI18n.tr(this, "删除失败"), "无法打开系统授权，请在系统相册里删除这张照片。")
                        }
                        return@runOnUiThread
                    }
                    is GallerySaver.DeleteResult.Failed -> {
                        showError(MoonI18n.tr(this, "删除失败"), result.reason)
                        return@runOnUiThread
                    }
                    GallerySaver.DeleteResult.Deleted -> Unit
                }
                playHaptic(HapticCue.CONFIRM)
                importLinkStore.remove(photo.uri)
                recipeCovers.removePhoto(photo.uri)
                sourceLinks = sourceLinks - photo.uri.toString()
                resultDetails = resultDetails - photo.uri.toString()
                appPhotos.removeAll { it.uri == photo.uri }
                cachedRollGroups = null
                cachedProjection = null
                updateLibraryThumbnail()
                val items = viewerItems()
                if (items.isEmpty()) {
                    currentPhotoIndex = -1
                    returnToCamera()
                } else {
                    val siblings = groupBefore?.entries.orEmpty().map { it.value.stableId }.toSet()
                    val siblingIndex = items.indexOfFirst {
                        it is ViewerItem.Saved && it.stableId in siblings
                    }
                    if (siblingIndex >= 0) showPhotoAt(siblingIndex)
                    else if (viewerOpenedFromTimeline) closePhotoViewer()
                    else returnToCamera()
                }
            }
        }
    }

    private fun returnToCamera() {
        setTimelineMedia(null)
        viewerOpenedFromTimeline = false
        binding.rollTimelineOverlay.visibility = View.GONE
        binding.resultOverlay.visibility = View.GONE
        bindViewerSourceActions(null)
        clearTimelineTiles()
        timelineRecycler.setRows(emptyList(), null); lastTimelineRenderKey = null
        returnAlbumAnchor = null
        binding.frontCameraButton.visibility = View.GONE
        previews.clear(binding.resultImage)
        clearViewerThumbs()
        viewingId = null
        binding.compareResultButton.visibility = View.GONE
        currentImportedOriginalUri = null
        showingImportedOriginal = false
        binding.generationEffect.stop()
        setResultZoom(1f, animated = false)
        updateProcessingIndicators()
        updateRotationSensorRegistration()
        resumeCameraSession()
    }

    private fun startPausedRetry(id: String, localOnly: Boolean) {
        val saved = if (localOnly) generationStore.retryLocalSave(id) else generationStore.markQueued(id)
        if (!saved) {
            showMoonNotice(getString(R.string.moon_photo_retry_not_started), Toast.LENGTH_LONG)
            refreshGenerationState()
            return
        }
        val scheduled = runCatching {
            if (localOnly) GenerationWorkScheduler.enqueueLocal(this) else GenerationWorkScheduler.enqueue(this)
        }.isSuccess
        refreshGenerationState()
        showMoonNotice(getString(when {
            !scheduled -> R.string.moon_photo_retry_scheduler_failed
            localOnly -> R.string.moon_photo_retry_local_queued
            else -> R.string.moon_photo_retry_remote_queued
        }), Toast.LENGTH_LONG)
    }

    private fun samePausedRoute(current: PendingGeneration): Boolean = when (val route = current.apiRoute()) {
                    MoonQueuedApiRoute.Legacy -> current.provider.canEdit &&
                        runCatching { imageProfiles.ticketForLegacy(current.provider, current.configRevision,
                            requireNotNull(current.provider.editModel(current.quality)))?.let(imageProfiles::claim) != null }
                            .getOrDefault(false)
                    is MoonQueuedApiRoute.Bound -> route.ticket.provider == current.provider &&
                        route.ticket.model == current.provider.editModel(current.quality) &&
                        openMoonApiProfiles(this).list().any { profile ->
                            profile.id == route.ticket.id && profile.version == route.ticket.version &&
                                profile.draft.provider == route.ticket.provider &&
                                profile.draft.model == route.ticket.model && profile.hasStoredKey
                        }
                    MoonQueuedApiRoute.Unavailable -> false
                }

    private fun confirmRetryAfterSend(id: String) {
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "只重试这张？"))
            .setMessage(MoonI18n.tr(this, "上一单可能已被服务商接收或计费。请先核对服务商记录。确认后会用原配置再次发送这张，可能再次计费；其他图片不受影响。"))
            .setNegativeButton(MoonI18n.tr(this, "返回"), null)
            .setPositiveButton(MoonI18n.tr(this, "已核对，重试这张")) { _, _ ->
                val live = generationStore.find(id)
                if (live == null || live.pausedAction != GenerationPausedAction.REVIEW_CHARGES ||
                    live.status != GenerationStatus.PAUSED || !File(live.sourcePath).isFile || !samePausedRoute(live)) {
                    showMoonNotice(MoonI18n.tr(this, "原照片副本、任务或 API 配置已变化，请从原片重新发起。"), Toast.LENGTH_LONG)
                    return@setPositiveButton
                }
                val reservation = budgetStore.tryReserve(live.quality, live.provider)
                if (reservation == null) {
                    showError(MoonI18n.tr(this, "无法预约重试额度"), "本机预算不足或无法估价。前一次请求可能已计费，请先核对。")
                    return@setPositiveButton
                }
                val newId = UUID.randomUUID().toString()
                if (!generationStore.replaceUncertainWithRetry(id, newId, reservation)) {
                    budgetStore.release(live.copy(id = newId, reservation = reservation), status = "retry_not_started")
                    showMoonNotice(getString(R.string.moon_photo_retry_not_started), Toast.LENGTH_LONG)
                    return@setPositiveButton
                }
                val scheduled = runCatching { GenerationWorkScheduler.enqueue(this) }.isSuccess
                refreshGenerationState()
                showMoonNotice(getString(if (scheduled) R.string.moon_photo_retry_remote_queued
                    else R.string.moon_photo_retry_scheduler_failed), Toast.LENGTH_LONG)
            }.showMoonConfirmation(this, forceModern = settingsOpen)
    }

    private fun showPausedCloudJob(current: PendingGeneration, details: String, onDismiss: () -> Unit) {
        val hasJob = !current.cloudJobId.isNullOrBlank()
        val points = MoonCloud.pointsFor(current.cloudModel, current.cloudResolution)
        // 扣点去向单独一行说清：未扣、已退回，还是已扣待服务器判定。
        val pointsNote = when {
            details.contains("已退回") -> "扣点去向：$points 点已退回余额。"
            details.contains("点数不够") || details.contains("未扣点") || details.contains("没扣") ->
                "扣点去向：未扣点。"
            details.contains("保留期") || details.contains("没有这张") ->
                "扣点去向：本次 $points 点已扣且成片已过期清理。点「重试」重新冲洗会再扣 $points 点。"
            details.contains("已清理") ->
                "扣点去向：服务器上找不到这个任务，点数以余额为准。点「重试」重新冲洗会扣 $points 点。"
            hasJob -> "扣点去向：本次 $points 点已扣。服务器判定失败时自动退回，勿重复提交同一张。"
            else -> "扣点去向：未确认扣点。重试用同一任务号，不会重复扣点。"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(MoonI18n.tr(this, "官方冲洗未完成"))
            .setMessage(
                MoonI18n.tr(this, "方案：${jobTitle(current)}\n服务：${jobServiceLabel(this, current)}") +
                    (if (current.resultWidth > 0) MoonI18n.tr(this, "\n实际分辨率：${current.resultWidth}×${current.resultHeight}") else "") +
                    MoonI18n.tr(this, "\n原因：") +
                    MoonI18n.tr(this, details.ifBlank { "没记录具体原因。" }) +
                    "\n\n" + MoonI18n.tr(this, pointsNote) +
                    if (hasJob && !details.contains("已退回") && !details.contains("保留期") &&
                        !details.contains("已清理") && !details.contains("没有这张"))
                        MoonI18n.tr(this, "\n服务器保留结果 7 天。点「重新取结果」再取一次，不重复扣点。")
                    else if (hasJob) MoonI18n.tr(this, "\n点「重试」重新冲洗这张。")
                    else MoonI18n.tr(this, "\n这张还没确认提交到服务器。点「重试」用同一任务号再发。")
            )
            .setNegativeButton(MoonI18n.tr(this, "关闭"), null)
            .setNeutralButton(MoonI18n.tr(this, "移除记录")) { _, _ ->
                val live = generationStore.find(current.id)
                if (live?.status == GenerationStatus.PAUSED) deletePendingGeneration(live)
                refreshGenerationState()
            }
        if (hasJob && (details.contains("已退回") || details.contains("保留期") ||
                details.contains("已清理") || details.contains("没有这张"))) {
            // Server job is finished (refunded or result purged): refetching
            // can only repeat the same answer. Offer the real retry, which
            // bumps the attempt suffix so it cannot collide with the old job.
            dialog.setPositiveButton(MoonI18n.tr(this, "重试")) { _, _ -> retryPausedCloudAfterFailure(current) }
        } else if (hasJob) {
            dialog.setPositiveButton(MoonI18n.tr(this, "重新取结果")) { _, _ -> refetchCloudResult(current) }
        } else if (details.contains("点数不够")) {
            dialog.setPositiveButton(MoonI18n.tr(this, "看额度")) { _, _ ->
                showSettings(firstRun = false); settingsUi.show(MoonSettingsPanel.Page.CLOUD)
            }
            dialog.setNeutralButton(MoonI18n.tr(this, "重试")) { _, _ -> retryPausedCloudJob(current) }
        } else {
            dialog.setPositiveButton(MoonI18n.tr(this, "重试")) { _, _ -> retryPausedCloudJob(current) }
        }
        dialog.showMoonConfirmation(this, forceModern = settingsOpen).setOnDismissListener { onDismiss() }
    }

    /** 未提交到服务器的官方冲洗手动重试：同任务号幂等，不重复扣点。 */
    private fun retryPausedCloudJob(job: PendingGeneration) {
        val live = generationStore.find(job.id)
        if (live == null || live.status != GenerationStatus.PAUSED || !live.cloudJobId.isNullOrBlank()) {
            showMoonNotice(MoonI18n.tr(this, "任务状态已变化，不用重试了。"), Toast.LENGTH_LONG)
            refreshGenerationState()
            return
        }
        if (!File(live.sourcePath).isFile) {
            showMoonNotice(MoonI18n.tr(this, "原照片副本不在了，请从原片重新发起。"), Toast.LENGTH_LONG)
            return
        }
        if (!generationStore.requeuePausedCloud(live.id, manual = true)) {
            showMoonNotice(MoonI18n.tr(this, "没排上重试，稍后再试。"), Toast.LENGTH_LONG)
            return
        }
        val scheduled = runCatching { GenerationWorkScheduler.enqueue(this) }.isSuccess
        refreshGenerationState()
        showMoonNotice(
            if (scheduled) "已重新排队，用同一任务号重试，不会重复扣点。"
            else "已重新排队，网络恢复后会继续。不会重复扣点。",
            Toast.LENGTH_LONG)
    }

    /** 服务器任务已失败退点/结果过期后的手动重试：新尝试号，不与旧任务撞幂等键。 */
    private fun retryPausedCloudAfterFailure(job: PendingGeneration) {
        val live = generationStore.find(job.id)
        if (live == null || live.status != GenerationStatus.PAUSED || live.cloudJobId.isNullOrBlank()) {
            showMoonNotice(MoonI18n.tr(this, "任务状态已变化，不用重试了。"), Toast.LENGTH_LONG)
            refreshGenerationState()
            return
        }
        if (!File(live.sourcePath).isFile) {
            showMoonNotice(MoonI18n.tr(this, "原照片副本不在了，请从原片重新发起。"), Toast.LENGTH_LONG)
            return
        }
        if (!generationStore.requeuePausedCloudAfterFailure(live.id, manual = true)) {
            showMoonNotice(MoonI18n.tr(this, "没排上重试，稍后再试。"), Toast.LENGTH_LONG)
            return
        }
        val scheduled = runCatching { GenerationWorkScheduler.enqueue(this) }.isSuccess
        refreshGenerationState()
        showMoonNotice(
            if (scheduled) "已重新排队冲洗这张。"
            else "已重新排队，网络恢复后会继续。",
            Toast.LENGTH_LONG)
    }

    /** 凭服务器 job_id 再取一次结果：成功走现有保存流程，失败退点已由账本记录。 */
    private fun refetchCloudResult(job: PendingGeneration) {
        val jobId = job.cloudJobId ?: return
        showMoonNotice(MoonI18n.tr(this, "正在向服务器取结果…"), Toast.LENGTH_SHORT)
        galleryExecutor.execute {
            val result = runCatching {
                MoonCloud.fetchJobResult(this, jobId, job.cloudModel, job.cloudResolution)
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                result.fold(
                    onSuccess = { refetched ->
                        when (refetched) {
                            is MoonCloud.RefetchResult.Done -> {
                                val live = generationStore.find(job.id)
                                if (live == null || live.status != GenerationStatus.PAUSED) {
                                    showMoonNotice(MoonI18n.tr(this, "任务状态已变化，成片没重复保存。"), Toast.LENGTH_LONG)
                                    return@fold
                                }
                                val resultFile = File(File(live.sourcePath).parentFile, "moon_result_${live.id}.jpg")
                                val written = runCatching { resultFile.outputStream().use { it.write(MoonWatermark.apply(this, refetched.jpegBytes)) } }.isSuccess
                                if (!written) {
                                    showMoonNotice(MoonI18n.tr(this, "成片取回了，但写不进本机。稍后再取一次。"), Toast.LENGTH_LONG)
                                    return@fold
                                }
                                generationStore.markResultReady(live.id, resultFile.absolutePath, null)
                                runCatching { GenerationWorkScheduler.enqueueLocal(this) }
                                refreshGenerationState()
                                showMoonNotice(MoonI18n.tr(this, "成片取回来了，正在保存为新版本。"), Toast.LENGTH_LONG)
                            }
                            is MoonCloud.RefetchResult.Failed -> {
                                generationStore.updatePausedError(job.id,
                                    "官方冲洗失败，${refetched.pointsRefunded} 点已退回余额。")
                                refreshGenerationState()
                                showMoonNotice(MoonI18n.tr(this, "服务器那边冲洗失败，${refetched.pointsRefunded} 点已退回余额。点这张任务选「重试」可再冲。"), Toast.LENGTH_LONG)
                                refreshCloudRows()
                            }
                            is MoonCloud.RefetchResult.Pending ->
                                showMoonNotice(MoonI18n.tr(this, "服务器还在处理（${refetched.status}），过一会儿再取。"), Toast.LENGTH_LONG)
                            MoonCloud.RefetchResult.Expired -> {
                                generationStore.updatePausedError(job.id,
                                    "这张成片已过服务器 7 天保留期，图片已清理。")
                                refreshGenerationState()
                                showMoonNotice(MoonI18n.tr(this, "服务器上已经没有这张的结果了（保留 7 天）。点这张任务选「重试」可再冲，会再扣点。"), Toast.LENGTH_LONG)
                            }
                        }
                    },
                    onFailure = { error ->
                        if (error is MoonCloud.AuthExpiredException && MoonAccount.isLoggedIn(this))
                            showMoonNotice(MoonI18n.tr(this, "登录过期了，去设置首页重新登录账号后再取结果。"), Toast.LENGTH_LONG)
                        else if (error is MoonCloud.AuthExpiredException) confirmCloudReregister()
                        else showMoonNotice(error.message ?: "没取到结果，检查网络后再试。", Toast.LENGTH_LONG)
                    }
                )
            }
        }
    }

    /** 401 自愈：明确告知旧余额找不回，确认后才重新注册。 */
    private fun confirmCloudReregister() {
        AlertDialog.Builder(this)
            .setTitle(MoonI18n.tr(this, "官方冲洗登录失效"))
            .setMessage(MoonI18n.tr(this, "设备登录已经作废，设备里的余额找不回。账号点数不受影响，登录账号就能继续冲。重新注册设备不送点。"))
            .setNegativeButton(MoonI18n.tr(this, "先不"), null)
            .setPositiveButton(MoonI18n.tr(this, "重新注册")) { _, _ ->
                showMoonNotice(MoonI18n.tr(this, "正在重新注册…"), Toast.LENGTH_SHORT)
                galleryExecutor.execute {
                    val result = runCatching { MoonCloud.reregister(this) }
                    runOnUiThread {
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        refreshCloudRows()
                        if (settingsOpen) settingsUi.show(MoonSettingsPanel.Page.CLOUD)
                        result.fold(
                            onSuccess = { showMoonNotice(MoonI18n.tr(this, "重新注册好了，剩余 $it 点。"), Toast.LENGTH_LONG) },
                            onFailure = { showMoonNotice(it.message ?: "重新注册没成功，检查网络后再试。", Toast.LENGTH_LONG) }
                        )
                    }
                }
            }
            .showMoonConfirmation(this, forceModern = settingsOpen)
    }

    private fun showPausedJob(job: PendingGeneration, onDismiss: () -> Unit = {}) {
        val current = generationStore.find(job.id)?.takeIf { it.status == GenerationStatus.PAUSED }
        if (current == null) {
            showMoonNotice(getString(R.string.moon_photo_retry_not_started), Toast.LENGTH_LONG)
            onDismiss()
            return
        }
        val details = current.lastError.orEmpty()
        if (current.isCloud && current.pausedAction != GenerationPausedAction.RETRY_LOCAL_SAVE) {
            showPausedCloudJob(current, details, onDismiss)
            return
        }
        val dialog = AlertDialog.Builder(this).setNegativeButton(MoonI18n.tr(this, "关闭"), null)
        when (current.pausedAction) {
            GenerationPausedAction.RETRY_LOCAL_SAVE -> dialog
                .setTitle(MoonI18n.tr(this, "成片暂未保存"))
                .setMessage(MoonI18n.tr(this, details.ifBlank { "成片已生成。" }) + MoonI18n.tr(this, " }}\n\n重试只保存到本机，不会重新上传或计费。").removePrefix(" }}"))
                .setPositiveButton(MoonI18n.tr(this, "重试保存")) { _, _ ->
                    startPausedRetry(current.id, localOnly = true)
                }
            GenerationPausedAction.RETRY_UNSENT -> {
                val exactRoute = samePausedRoute(current)
                dialog.setTitle(MoonI18n.tr(this, "尚未发送"))
                    .setMessage(MoonI18n.tr(this, details.ifBlank { "服务配置不可用，照片未发送。" }) + MoonI18n.tr(this, " }}\n\n扣点去向：未发送，未扣 Moon 点数，服务商未收到，不产生费用。\n").removePrefix(" }}") +
                        MoonI18n.tr(this, if (exactRoute) "可按原服务配置重新提交。" else "若要更换服务，请先取消本任务，再从相册发起。"))
                    .setNeutralButton(MoonI18n.tr(this, "取消任务")) { _, _ ->
                        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "取消这项未发送任务？"))
                            .setMessage(MoonI18n.tr(this, "只移除任务及临时副本，不删除相册原片。"))
                            .setNegativeButton(MoonI18n.tr(this, "返回"), null)
                            .setPositiveButton(MoonI18n.tr(this, "取消任务")) { _, _ ->
                                val live = generationStore.find(current.id)
                                if (live?.pausedAction == GenerationPausedAction.RETRY_UNSENT) deletePendingGeneration(live)
                            }.showMoonConfirmation(this, destructive = true, forceModern = settingsOpen)
                    }
                if (exactRoute) dialog.setPositiveButton(MoonI18n.tr(this, "重新提交")) { _, _ ->
                    startPausedRetry(current.id, localOnly = false)
                }
            }
            GenerationPausedAction.OUTPUT_MISSING -> dialog
                .setTitle(MoonI18n.tr(this, "成片文件不可用"))
                .setMessage(MoonI18n.tr(this, details.ifBlank { "设备上已找不到成片文件。" }) + MoonI18n.tr(this, " }}\n\n扣点去向：未扣 Moon 点数，服务商费用以其账单为准。此任务不会重新上传照片。记录会在 7 天后自动清除，也可现在移除。").removePrefix(" }}"))
                .setPositiveButton(MoonI18n.tr(this, "移除记录")) { _, _ ->
                    generationStore.dismissPaused(current.id)
                    refreshGenerationState()
                }
            GenerationPausedAction.REVIEW_CHARGES -> {
                val canRetry = File(current.sourcePath).isFile && samePausedRoute(current)
                dialog.setTitle(MoonI18n.tr(this, "这张冲洗未完成"))
                    .setMessage(MoonI18n.tr(this, "方案：${jobTitle(current)}\n服务：${jobServiceLabel(this, current)}\n原因：")+
                        MoonI18n.tr(this, details.ifBlank { "旧任务未记录具体原因，无法判断是图片、提示词还是服务问题。" }) +
                        MoonI18n.tr(this, "\n\n扣点去向：自备服务未扣 Moon 点数，服务商是否计费以其账单为准。\n请先核对服务商记录或账单。")+
                        MoonI18n.tr(this, if (canRetry) "不会自动重发。" else "当前原配置或临时副本不可用，请从相册原片调整后重新发起。"))
                if (canRetry) dialog.setPositiveButton(MoonI18n.tr(this, "重试这张…")) { _, _ -> confirmRetryAfterSend(current.id) }
                dialog.setNeutralButton(MoonI18n.tr(this, "移除记录")) { _, _ ->
                    generationStore.dismissPaused(current.id)
                    refreshGenerationState()
                }
            }
        }
        dialog.showMoonConfirmation(this, forceModern = settingsOpen).setOnDismissListener { onDismiss() }
    }

    private fun budgetAllows(quality: PhotoQuality, provider: ImageProvider): Boolean =
        MoonCloud.enabled(this) ||
            (!(provider in listOf(ImageProvider.HUNYUAN, ImageProvider.BAIDU) && budgetStore.snapshot().limitUsd != null) &&
                budgetStore.canReserve(quality, provider))

    private fun ensureBudgetAvailable(quality: PhotoQuality, provider: ImageProvider): Boolean {
        if (MoonCloud.enabled(this)) return true
        if (provider in listOf(ImageProvider.HUNYUAN, ImageProvider.BAIDU) && budgetStore.snapshot().limitUsd != null) {
            showError(MoonI18n.tr(this, "本机预算无法核验"), "此服务暂无本机价格估算；旧预算限制生效时，请先选择有预估价格的服务。")
            return false
        }
        if (budgetStore.canReserve(quality, provider)) return true
        showBudgetLimitReached()
        return false
    }

    private fun showBudgetLimitReached() {
        val snapshot = budgetStore.snapshot()
        val limit = snapshot.limitUsd ?: return
        playHaptic(HapticCue.REJECT)
        AlertDialog.Builder(this)
            .setTitle(MoonI18n.tr(this, "本月额度已用完"))
            .setMessage(
                "本机已记账 $${formatUsd(snapshot.spentUsd)}，月度估算限额 $${formatUsd(limit)}。这是你以前设置的本机限额；当前费用页不需输入预算。"
            )
            .setPositiveButton(MoonI18n.tr(this, "移除旧限额")) { _, _ ->
                budgetStore.setLimitUsd(null)
                updateBudgetIndicator()
                showMoonNotice(MoonI18n.tr(this, "已移除旧限额，本次未自动重试"), Toast.LENGTH_SHORT)
            }
            .setNegativeButton(MoonI18n.tr(this, "关闭"), null)
            .show()
    }

    private fun showCaptureFlash() {
        binding.captureFlash.animate().cancel()
        binding.captureFlash.alpha = 0f
        binding.captureFlash.animate().alpha(0.68f).setDuration(55).withEndAction {
            binding.captureFlash.animate().alpha(0f).setDuration(130).start()
        }.start()
    }

    private fun autoDevelop() = false

    private fun coverId(preset: GradePreset): String = gradePresets.archive.find(preset)?.preset?.id ?: preset.id

    private fun coverPhoto(item: ViewerItem?): GallerySaver.SavedPhoto? {
        val photo = (item as? ViewerItem.Saved)?.photo ?: return null
        if (showingImportedOriginal) return null
        return photo.takeIf { PhotoKind.of(it.displayName) == PhotoKind.GENERATED }
    }

    private fun viewedPhotoUri(item: ViewerItem.Saved): Uri =
        if (showingImportedOriginal) currentImportedOriginalUri ?: item.photo.uri else item.photo.uri

    private fun showPhotoParameters(uri: Uri, stableId: String) {
        val readContext = applicationContext.createConfigurationContext(resources.configuration)
        galleryExecutor.execute {
            val details = MoonPhotoParameters.read(readContext, uri)
            runOnUiThread {
                val current = currentViewerItem() as? ViewerItem.Saved
                if (isFinishing || isDestroyed || current?.stableId != stableId || viewedPhotoUri(current) != uri) return@runOnUiThread
                AlertDialog.Builder(this)
                    .setTitle(R.string.moon_photo_param_title)
                    .setMessage(details)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    /** 举报 AI 成片（Play AI 内容政策）：App 内表单直达 Gateway，不跳邮件。 */
    private fun showReportContent(jobId: String?, recipeTitle: String?) {
        val reasons = listOf(
            "sexual" to MoonI18n.t(this, "色情/裸露", "Sexual or nude content"),
            "violent" to MoonI18n.t(this, "暴力/血腥", "Violent or graphic content"),
            "hateful" to MoonI18n.t(this, "仇恨/歧视", "Hateful content"),
            "child_safety" to MoonI18n.t(this, "涉及未成年人安全", "Child safety concern"),
            "copyright" to MoonI18n.t(this, "版权/冒充", "Copyright or impersonation"),
            "other" to MoonI18n.t(this, "其他", "Other"),
        )
        var picked = 0
        val detail = android.widget.EditText(this).apply {
            hint = MoonI18n.t(this@MainActivity, "补充说明（可选）", "Details (optional)")
            minLines = 2
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f).toInt(), dp(4f).toInt(), dp(20f).toInt(), 0)
            addView(detail)
        }
        AlertDialog.Builder(this)
            .setTitle(MoonI18n.t(this, "举报此成片", "Report this image"))
            .setSingleChoiceItems(reasons.map { it.second }.toTypedArray(), 0) { _, i -> picked = i }
            .setView(box)
            .setNegativeButton(MoonI18n.t(this, "取消", "Cancel"), null)
            .setPositiveButton(MoonI18n.t(this, "提交举报", "Submit report")) { _, _ ->
                galleryExecutor.execute {
                    val result = runCatching {
                        MoonAccount.reportContent(applicationContext, reasons[picked].first,
                            detail.text.toString().trim(), jobId, recipeTitle)
                    }
                    runOnUiThread {
                        showMoonNotice(result.fold(
                            onSuccess = { MoonI18n.t(this, "已收到举报，我们会审核处理。", "Report received. We will review it.") },
                            onFailure = { it.message ?: MoonI18n.t(this, "没提交成功，检查网络后再试。", "Could not submit. Check your connection and try again.") },
                        ), Toast.LENGTH_LONG)
                    }
                }
            }.show()
    }

    private fun showRecipeCoverMenu() {
        val item = currentViewerItem() as? ViewerItem.Saved ?: return
        val shownUri = viewedPhotoUri(item)
        val allowAi4k = !showingImportedOriginal && PhotoKind.of(item.photo.displayName) == PhotoKind.GENERATED && shownUri == item.photo.uri
        val photo = coverPhoto(item)
        val presets = if (photo != null) gradePresets.all().distinctBy(::coverId) else emptyList()
        val preset = photo?.let { viewerRecipe(it.uri) }?.let { known -> presets.singleOrNull { it.id == known.id } }
        fun set(target: GradePreset) {
            if (photo == null) return
            val id = coverId(target)
            val previous = recipeCovers.get(id)
            if (previous == photo.uri) return
            if (!canReadPhotoUri(photo.uri)) {
                showMoonNotice(MoonI18n.tr(this, "照片无法读取，封面未更换"), Toast.LENGTH_SHORT)
                return
            }
            recipeCovers.set(id, photo.uri)
            updateRetroControls()
            showMoonNotice(MoonI18n.tr(this, "已设置「${target.recipe.title}」的封面"), Toast.LENGTH_SHORT)
        }
        val resetTargets = presets.filter { (it == preset && recipeCovers.get(coverId(it)) != null) ||
            photo != null && recipeCovers.get(coverId(it)) == photo.uri }
        androidx.appcompat.widget.PopupMenu(this, binding.viewerCoverMenu).apply {
            menu.add(0, 3, 0, R.string.moon_photo_param_title)
            if (!showingImportedOriginal && PhotoKind.of(item.photo.displayName) == PhotoKind.GENERATED)
                menu.add(0, 6, 5, MoonI18n.t(this@MainActivity, "举报此成片", "Report this image"))
            menu.add(0, 5, 4, MoonI18n.tr(this@MainActivity, "分享到相册"))
            if (allowAi4k) menu.add(0, 4, 3, R.string.moon_ai_4k_action)
            if (photo != null) menu.add(0, 1, 1, MoonI18n.tr(this@MainActivity, preset?.let { "设为「${it.recipe.title}」封面" } ?: "设为配方封面…"))
            if (resetTargets.isNotEmpty()) menu.add(0, 2, 2, MoonI18n.tr(this@MainActivity, "恢复默认封面"))
            setOnMenuItemClickListener { action ->
                val current = currentViewerItem() as? ViewerItem.Saved ?: return@setOnMenuItemClickListener false
                if (current.stableId != item.stableId || viewedPhotoUri(current) != shownUri) return@setOnMenuItemClickListener false
                if (action.itemId == 6) {
                    showReportContent(null, resultDetails[item.photo.uri.toString()]?.title)
                } else if (action.itemId == 5) {
                    shareToAlbum(shownUri)
                } else if (action.itemId == 3) {
                    showPhotoParameters(shownUri, item.stableId)
                } else if (action.itemId == 4 && allowAi4k && !showingImportedOriginal) {
                    showAi4kExport(item.photo)
                } else if (action.itemId == 1) {
                    if (preset != null) set(preset)
                    else showPresetLibrary(gradePresets, recipeCopy("选择要设置封面的配方"), gradePresets.selectedOrNull()?.id ?: "",
                        onSelect = ::set, bindActualPreview = ::bindRecipePreview)
                } else {
                    fun reset(target: GradePreset) {
                        recipeCovers.reset(coverId(target))
                        updateRetroControls()
                        showMoonNotice(MoonI18n.tr(this@MainActivity, "已恢复「${target.recipe.title}」的默认封面"), Toast.LENGTH_SHORT)
                    }
                    if (resetTargets.size == 1) reset(resetTargets.single())
                    else AlertDialog.Builder(this@MainActivity).setTitle(MoonI18n.tr(this@MainActivity, "恢复哪个配方的封面？"))
                        .setItems(resetTargets.map { it.recipe.title }.toTypedArray()) { _, i -> reset(resetTargets[i]) }.show()
                }
                true
            }
            show()
        }
    }

    private fun shareToAlbum(uri: Uri) {
        if (!MoonAccount.isLoggedIn(this)) {
            showMoonNotice(MoonI18n.tr(this, "先在设置首页登录账号，再分享到相册。"), Toast.LENGTH_LONG); return
        }
        showMoonNotice(MoonI18n.tr(this, "正在读取相册…"), Toast.LENGTH_SHORT)
        galleryExecutor.execute {
            val albums = runCatching { MoonAccount.albums(applicationContext) }.getOrElse {
                runOnUiThread { showMoonNotice(it.message ?: "没查到相册。", Toast.LENGTH_LONG) }; return@execute
            }
            runOnUiThread {
                val labels = albums.map { "${it.title} · ${it.photos} 张" } + "新建相册…"
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "分享到相册"))
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i < albums.size) uploadToAlbum(uri, albums[i])
                        else {
                            val field = android.widget.EditText(this).apply { hint = MoonI18n.tr(this, "相册名"); setSingleLine(true) }
                            AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "新建相册")).setView(field)
                                .setPositiveButton(MoonI18n.tr(this, "创建并分享")) { _, _ ->
                                    val title = field.text.toString().trim().ifBlank { "未命名相册" }
                                    galleryExecutor.execute {
                                        runCatching { MoonAccount.createAlbum(applicationContext, title) }
                                            .onSuccess { a -> runOnUiThread { uploadToAlbum(uri, a) } }
                                            .onFailure { e -> runOnUiThread { showMoonNotice(e.message ?: "建相册没成功。", Toast.LENGTH_LONG) } }
                                    }
                                }.setNegativeButton(MoonI18n.tr(this, "取消"), null).show()
                        }
                    }.setNegativeButton(MoonI18n.tr(this, "取消"), null).show()
            }
        }
    }

    private var albumUploading = false
    private fun uploadToAlbum(uri: Uri, album: MoonAccount.Album) {
        if (albumUploading) {
            showMoonNotice(MoonI18n.tr(this, "上一张还在上传，稍等一下"), Toast.LENGTH_SHORT); return
        }
        albumUploading = true
        showMoonNotice(MoonI18n.tr(this, "正在上传到「${album.title}」…"), Toast.LENGTH_SHORT)
        galleryExecutor.execute {
            val bytes = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= 25L * 1024 * 1024) { "Photo too large for album upload" }
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
            }.getOrNull()
            if (bytes == null) {
                runOnUiThread {
                    albumUploading = false
                    showMoonNotice(MoonI18n.tr(this, "照片读取失败或超过 25MB，未上传。"), Toast.LENGTH_LONG)
                }
                return@execute
            }
            runCatching { MoonAccount.uploadAlbumPhoto(applicationContext, album.id, bytes) }
                .onSuccess { url -> runOnUiThread {
                    albumUploading = false
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "${album.title} · $url")
                    runCatching { startActivity(Intent.createChooser(intent, "分享相册链接")) }
                        .onFailure { showMoonNotice(MoonI18n.tr(this, "已上传：$url"), Toast.LENGTH_LONG) }
                } }
                .onFailure { e -> runOnUiThread {
                    albumUploading = false
                    showMoonNotice(e.message ?: "上传没成功。", Toast.LENGTH_LONG)
                } }
        }
    }

    private fun showAi4kExport(photo: GallerySaver.SavedPhoto) {
        AlertDialog.Builder(this)
            .setTitle(R.string.moon_ai_4k_action)
            .setMessage(R.string.moon_ai_4k_confirm)
            .setPositiveButton(R.string.moon_ai_4k_action) { _, _ ->
                showMoonNotice(getString(R.string.moon_ai_4k_running), Toast.LENGTH_SHORT)
                galleryExecutor.execute {
                    val result = MoonAi4kExport.export(applicationContext, photo.uri)
                    if (result is MoonAi4kExport.Result.Saved) runCatching {
                        val links = ImportLinkStore(applicationContext)
                        links.originalFor(photo.uri)?.let { links.link(result.uri, it) }
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when (result) {
                            is MoonAi4kExport.Result.Saved -> {
                                showMoonNotice(getString(R.string.moon_ai_4k_saved, result.width, result.height), Toast.LENGTH_SHORT)
                                loadPhotoLibrary()
                            }
                            MoonAi4kExport.Result.AlreadyAtLeast4k ->
                                showMoonNotice(getString(R.string.moon_ai_4k_already), Toast.LENGTH_SHORT)
                            MoonAi4kExport.Result.FolderGrantMissing ->
                                showMoonNotice(MoonI18n.tr(this, "自定义文件夹授权已失效，请在设置里重新授权或改用 Moon 相册"), Toast.LENGTH_LONG)
                            MoonAi4kExport.Result.Failed ->
                                showMoonNotice(getString(R.string.moon_ai_4k_failed), Toast.LENGTH_SHORT)
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun bindRecipePreview(view: ImageView, preset: GradePreset): Boolean {
        if (preset.id == GradePresetStore.DEFAULT_ID) {
            view.background = MoonCoverPlaceholder(this)
            view.setImageDrawable(null)
            return false
        }
        view.background = MoonCoverPlaceholder(this)
        val id = coverId(preset)
        val custom = recipeCovers.get(id)
        if (custom == null) {
            previews.clear(view)
            // 卡顿专项（1.5.26）：封面走 MoonRecipeCoverFallback 后台解码+
            // 占位+tag 防复用错图。1.5.43：传当前 cover_url 让云端真实
            // 样图优先（磁盘缓存名带 URL 哈希），内置 recipe_art 只作
            // 下载失败/离线兜底，不再直绑遮蔽云端更新；无内置且无 URL
            // 返回 false 让调用方收起图位。
            val entry = gradePresets.archive.find(id)
            val hasBundled = entry?.hasCurrentBundledCover != false &&
                "$id.webp" in recipeArtFiles
            val coverUrl = entry?.localizedCoverUrl(this)?.takeIf { it.isNotBlank() }
                ?: preset.localizedCoverUrl(this).takeIf { it.isNotBlank() }
            if (!hasBundled && coverUrl == null) {
                view.setImageDrawable(null)
                view.contentDescription = null
                return false
            }
            view.contentDescription = if (id.startsWith("ml-fx-"))
                getString(R.string.moon_future_cover, preset.recipe.title) else null
            return MoonRecipeCoverFallback.bind(this, view, id, coverUrl)
        }
        view.contentDescription = if (id.startsWith("ml-fx-"))
            getString(R.string.moon_future_cover_user, preset.recipe.title) else null
        previews.showRecipeCover(view, custom, 320) { ok ->
            if (!ok) {
                val art = recipeReferenceArt(id)
                view.setImageDrawable(art)
                view.contentDescription = if (art != null && id.startsWith("ml-fx-"))
                    getString(R.string.moon_future_cover, preset.recipe.title) else null
            }
        }
        return true
    }

    private fun showQuickPresets(onUse: ((GradePreset) -> Unit)? = null) {
        val current = gradePresets.selectedOrNull()?.id ?: ""
        val auto = false
        val title = when {
            onUse != null -> recipeCopy("本次 AI 冲洗")
            currentCaptureFlow().kind == CaptureFlow.Kind.AUTO -> recipeCopy("AI 自动冲洗方案")
            else -> recipeCopy("预选 AI 冲洗方案")
        }
        showPresetLibrary(gradePresets, title, current, onSelect = { preset ->
            if (onUse != null) onUse(preset)
            else if (auto && preset.recipe.creative && preset.id != current) {
                AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "将创意方案用于自动冲洗？"))
                    .setMessage(MoonI18n.tr(this, "启用自动冲洗且不使用本地滤镜或 200 MP 时，拍照会上传副本，按「${preset.recipe.title}」重新创作。"))
                    .setNegativeButton(MoonI18n.tr(this, "取消"), null).setPositiveButton(MoonI18n.tr(this, "使用方案")) { _, _ ->
                        if (gradePresets.select(preset.id)) refreshGradeLabels()
                    }.showMoonConfirmation(this, forceModern = settingsOpen)
            } else if (gradePresets.select(preset.id)) refreshGradeLabels()
        }, bindActualPreview = ::bindRecipePreview,
            onExtra = { gradeDialogs.quickInput(gradePresets.selectedOrNull()?.id ?: "") { refreshGradeLabels() } })
    }

    private fun showPresetPackActions() {
        AlertDialog.Builder(this).setTitle(recipeCopy("Moon 方案包"))
            .setItems(arrayOf(recipeCopy("导入提示词文件"), recipeCopy("导出自定义方案 JSON"))) { _, index ->
                if (index == 0) {
                    openPromptDocument()
                } else if (gradePresets.all().none { it.custom }) {
                    showMoonNotice(recipeCopy("暂无可导出的自定义方案"), Toast.LENGTH_SHORT)
                } else {
                    runCatching { exportPresetPackLauncher.launch("Moon-Cam-自定义方案.json") }
                        .onFailure { showError(MoonI18n.tr(this, "无法保存方案包"), "请确认系统文件应用可用。") }
                }
            }.setNegativeButton(recipeCopy("关闭"), null).showMoonConfirmation(this)
    }

    private fun confirmPresetPackImport(recipes: List<GradeRecipe>) {
        // 解析已在后台 runCatching 兜底；预览/落盘在主线程，同样兜住不闪退。
        val (addition, skipped) = runCatching { gradePresets.previewImport(recipes) }
            .getOrElse {
                MoonErrorLog.record(this, "preset-import", "preview: ${it.message}")
                showError(recipeCopy("未导入提示词"), recipeCopy("方案库暂时不可用，现有方案未改动。"))
                return
            }
        if (addition.isEmpty()) {
            showError(recipeCopy("没有新增方案"), recipeCopy("名称或提示词内容已存在，或自定义方案已达上限。现有方案未改动。"))
            return
        }
        val byCategory = addition.groupingBy { it.category }.eachCount()
        val details = PresetCategory.entries.mapNotNull { category ->
            byCategory[category]?.let {
                getString(R.string.moon_pack_category_count,
                    MoonRecipePresentation.categoryLabel(this, category), it)
            }
        }.joinToString("\n")
        val preview = addition.take(8).joinToString("\n") { "• ${it.title}" } +
            (if (addition.size > 8) "\n" + getString(R.string.moon_pack_more, addition.size - 8) else "")
        AlertDialog.Builder(this).setTitle(getString(R.string.moon_pack_import_title, addition.size))
            .setMessage(preview + "\n\n" + details +
                (if (skipped > 0) "\n" + getString(R.string.moon_pack_skipped, skipped) else "") +
                "\n\n" + recipeCopy("加入「我的提示词」。仅保存到本机，不会上传、生成或切换当前方案。生成方式按每条的分类处理，不是场景分类。"))
            .setPositiveButton(recipeCopy("导入")) { _, _ ->
                val result = runCatching { gradePresets.importRecipes(recipes) }
                    .getOrElse {
                        MoonErrorLog.record(this, "preset-import", "import: ${it.message}")
                        PresetImportResult(0, recipes.size, false)
                    }
                if (result.saved) {
                    showMoonNotice(getString(R.string.moon_pack_imported, result.added, result.skipped), Toast.LENGTH_LONG)
                    gradeDialogs.open(gradePresets.selectedOrNull()?.id ?: "", false) { refreshGradeLabels() }
                } else showError(recipeCopy("未导入方案包"), recipeCopy("无法在本机保存方案。"))
            }.setNegativeButton(recipeCopy("取消"), null).showMoonConfirmation(this)
    }

    private fun usesLightChrome() = MoonAppearance.isDay(this)

    private fun applyAppearance(choice: MoonAppearance.Choice) {
        if (choice == MoonAppearance.choice(this)) return
        val apply = {
            if (MoonAppearance.save(this, choice)) {
                settingsUi.apiKey.text?.clear()
                recreate()
            } else showMoonNotice(MoonI18n.tr(this, "未能保存外观设置"), Toast.LENGTH_SHORT)
        }
        if (providerDraftDirty()) confirmDiscardProviderDraft { apply() } else apply()
    }

    private fun providerDraftDirty() =
        settingsUi.apiKey.text?.isNotBlank() == true || workspaceDraftDirty() ||
            (settingsProvider.canEdit && (settingsProfile == null ||
                settingsUi.profileAlias.text?.toString()?.trim() != settingsProfile?.draft?.alias ||
                settingsModel != settingsProfile?.draft?.model))

    private fun confirmDiscardProviderDraft(onDiscard: () -> Unit) {
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "放弃未保存的服务配置？"))
            .setMessage(MoonI18n.tr(this, "已保存的配置和密钥不会受影响。"))
            .setNegativeButton(MoonI18n.tr(this, "继续编辑"), null)
            .setPositiveButton(MoonI18n.tr(this, "放弃修改")) { _, _ ->
                loadSettingsProfile(activeImageProfile())
                updateProviderSettings()
                onDiscard()
            }.show()
    }

    private fun settingsBack() {
        if (settingsUi.page != MoonSettingsPanel.Page.HELP_ANSWER &&
            settingsUi.consumeHelpDeepLinkReturn()) {
            settingsUi.show(MoonSettingsPanel.Page.HELP_ANSWER)
            return
        }
        if (settingsUi.page == MoonSettingsPanel.Page.HOME) {
            hideSettings(animated = true)
            return
        }
        val back = {
            val parent = settingsUi.backPage()
            settingsUi.show(parent)
        }
        if (settingsUi.page == MoonSettingsPanel.Page.SERVICE && providerDraftDirty()) confirmDiscardProviderDraft(back)
        else back()
    }

    private fun showSettings(firstRun: Boolean) {
        cancelCameraCountdown()
        if (recordingBlocks()) return
        setDrawer(false)
        if (settingsOpen || deferCameraExit { showSettings(firstRun) }) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        stopCameraSession()
        settingsOpen = true
        // 界面先行：遮罩先出现并动画，面板构建/内容刷新延后一帧。
        binding.settingsOverlay.animate().cancel()
        binding.settingsOverlay.visibility = View.VISIBLE
        syncScreenOrientation()
        binding.settingsOverlay.bringToFront()
        binding.settingsOverlay.alpha = 0f
        binding.settingsOverlay.translationY = dp(12f)
        binding.settingsOverlay.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180L)
            .start()
        updateRotationSensorRegistration()
        binding.settingsOverlay.post {
            if (isDestroyed || isFinishing || !settingsOpen) return@post
            loadSettingsProfile(activeImageProfile())
            updateSettingsContent()
            if (firstRun || settingsUi.page == MoonSettingsPanel.Page.HOME) settingsUi.show(if (firstRun) MoonSettingsPanel.Page.SERVICE else MoonSettingsPanel.Page.HOME)
            refreshGradeLabels()
            refreshCameraSettingLabels()
            android.util.Log.i("MoonPerf", "settings open ${android.os.SystemClock.elapsedRealtime() - t0}ms")
            if (firstRun) settingsUi.apiKey.post { settingsUi.apiKey.requestFocus() }
        }
    }

    private fun hideSettings(animated: Boolean) {
        settingsOpen = false
        updateDirectSummary()
        settingsUi.apiKey.clearFocus()
        binding.settingsOverlay.animate().cancel()
        if (!animated) {
            binding.settingsOverlay.visibility = View.GONE
            binding.settingsOverlay.alpha = 0f
            binding.settingsOverlay.translationY = 0f
            updateRotationSensorRegistration()
            resumeCameraSession()
            return
        }
        binding.settingsOverlay.animate()
            .alpha(0f)
            .translationY(dp(12f))
            .setDuration(140L)
            .withEndAction {
                binding.settingsOverlay.visibility = View.GONE
                binding.settingsOverlay.translationY = 0f
                updateRotationSensorRegistration()
                resumeCameraSession()
            }
            .start()
    }

    private fun updateSettingsButton() {
        binding.settingsButton.setBackgroundResource(android.R.color.transparent)
        binding.settingsButton.imageTintList = ColorStateList.valueOf(getColor(R.color.chrome_fg))
    }

    private fun loadSettingsProfile(profile: MoonApiProfile?) {
        settingsProfile = profile
        settingsProvider = profile?.draft?.provider ?: ImageProvider.LOCAL
        settingsModel = profile?.draft?.model
    }

    private fun refreshProviderStatus() {
        val saved = settingsProfile?.let { selection ->
            runCatching { imageProfiles.list().firstOrNull { it.id == selection.id && it.version == selection.version } }
                .getOrNull()
        }
        val provider = settingsProvider
        val ready = saved?.hasStoredKey == true
        settingsUi.showServiceCapabilityStatus(MoonServiceCapabilityStatus.assess(
            isLocal = provider == ImageProvider.LOCAL,
            hasEditIntegration = provider.canEdit,
            hasVisionIntegration = provider.visionModel != null,
            hasKey = ready,
            missingWorkspace = provider.requiresWorkspace && saved?.draft?.workspace == null,
            verifiedVision = saved?.status?.visionVerified == true,
            verifiedImageEdit = saved?.status?.imageOutputVerified == true,
            historicalImageEdit = saved?.status?.historicImageOutput == true,
        ), saved?.status?.connection, saved?.id in pendingProfileProbes)
    }

    private fun showImageProviders(add: Boolean = false) {
        if (providerDraftDirty()) {
            confirmDiscardProviderDraft { showImageProviders(add) }
            return
        }
        if (add) {
            val entries = ImageProvider.entries.filter(ImageProvider::canEdit)
            AlertDialog.Builder(this).setTitle(R.string.moon_profile_add)
                .setItems(entries.map { it.displayName }.toTypedArray()) { _, index ->
                    loadSettingsProfile(null)
                    settingsProvider = entries[index]
                    settingsModel = settingsProvider.editModel(PhotoQuality.HIGH)
                    updateProviderSettings()
                }.setNegativeButton(android.R.string.cancel, null).showMoonConfirmation(this, forceModern = true)
            return
        }
        val profiles = runCatching { imageProfiles.list() }.getOrElse {
            showMoonNotice(getString(R.string.moon_profile_storage_error)); return
        }
        val active = activeImageProfile()
        val labels = profiles.map { profile ->
            val selected = if (profile.id == active?.id) " ✓" else ""
            "${profile.draft.alias}$selected · ${profile.draft.provider.catalogName} · ${profile.draft.model}"
        }
        AlertDialog.Builder(this).setTitle(R.string.moon_profile_saved)
            .setItems((labels + getString(R.string.moon_profile_add)).toTypedArray()) { _, index ->
                if (index == profiles.size) showImageProviders(add = true)
                else { loadSettingsProfile(profiles[index]); updateProviderSettings() }
            }.setNegativeButton(android.R.string.cancel, null).showMoonConfirmation(this, forceModern = true)
    }

    private fun refreshVisionProfileRow() {
        val result = runCatching { imageProfiles.activeVision() }
        settingsUi.visionProfile.value(result.getOrNull()?.draft?.alias ?: getString(
            if (result.isSuccess) R.string.moon_vision_profile_off else R.string.moon_profile_storage_error
        ))
    }

    private fun showVisionProfiles() {
        if (providerDraftDirty()) {
            confirmDiscardProviderDraft { showVisionProfiles() }
            return
        }
        val available = runCatching {
            imageProfiles.list().filter { it.hasStoredKey && it.draft.provider.visionModel != null } to imageProfiles.activeVision()
        }.getOrElse { showMoonNotice(getString(R.string.moon_profile_storage_error)); return }
        val (profiles, selected) = available
        if (profiles.isEmpty()) {
            AlertDialog.Builder(this).setTitle(R.string.moon_vision_profile_title)
                .setMessage(R.string.moon_vision_profile_no_profiles).setPositiveButton(android.R.string.ok, null)
                .showMoonConfirmation(this, forceModern = true)
            return
        }
        val options = listOf(getString(R.string.moon_vision_profile_off)) +
            profiles.map { getString(R.string.moon_vision_profile_option, it.draft.alias,
                visionProviderDisplayName(it.draft.provider), requireNotNull(it.draft.provider.visionModel)) }
        val selectedIndex = if (selected == null) 0 else profiles.indexOfFirst { it.id == selected.id } + 1
        AlertDialog.Builder(this).setTitle(R.string.moon_vision_profile_title)
            .setSingleChoiceItems(options.toTypedArray(), selectedIndex) { picker, index ->
                picker.dismiss()
                val profile = profiles.getOrNull(index - 1)
                fun select() {
                    if (runCatching { imageProfiles.activateVision(profile?.id, profile?.version) }.getOrDefault(false)) {
                        refreshVisionProfileRow()
                    } else showMoonNotice(getString(R.string.moon_profile_storage_error))
                }
                if (profile == null) select() else AlertDialog.Builder(this)
                    .setTitle(R.string.moon_vision_profile_title)
                    .setMessage(getString(R.string.moon_vision_profile_use, profile.draft.alias,
                        visionProviderDisplayName(profile.draft.provider), requireNotNull(profile.draft.provider.visionModel)))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> select() }
                    .showMoonConfirmation(this, forceModern = true)
            }.setNegativeButton(android.R.string.cancel, null).showMoonConfirmation(this, forceModern = true)
    }

    private fun chooseProfileModel() {
        val models = PhotoQuality.entries.mapNotNull(settingsProvider::editModel).distinct()
        if (models.isEmpty()) return
        AlertDialog.Builder(this).setTitle(R.string.moon_profile_model)
            .setSingleChoiceItems(models.toTypedArray(), models.indexOf(settingsModel)) { dialog, index ->
                settingsModel = models[index]
                settingsUi.model.value(models[index])
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).showMoonConfirmation(this, forceModern = true)
    }

    private fun workspaceDraftDirty() = settingsProvider.requiresWorkspace &&
        settingsUi.workspaceId.text?.toString()?.trim().orEmpty() != settingsProfile?.draft?.workspace.orEmpty()

    private fun updateProviderSettings() {
        val active = activeImageProfile()
        val saved = settingsProfile
        val provider = settingsProvider
        val hasKey = saved?.hasStoredKey == true
        settingsUi.provider.value(saved?.draft?.alias ?: getString(R.string.moon_profile_select))
        refreshVisionProfileRow()
        settingsUi.service.note(active?.draft?.alias ?: getString(R.string.moon_profile_local))
        settingsUi.profileAlias.error = null
        settingsUi.profileAlias.setText(saved?.draft?.alias ?: provider.catalogName.takeIf { provider.canEdit }.orEmpty())
        settingsUi.model.value(settingsModel.orEmpty())
        settingsUi.workspaceId.visibility = if (provider.requiresWorkspace) View.VISIBLE else View.GONE
        settingsUi.workspaceId.setText(saved?.draft?.workspace.orEmpty())
        settingsUi.workspaceId.error = null
        settingsUi.apiKey.text?.clear()
        settingsUi.apiKey.error = null
        settingsUi.credentialBlock.visibility = if (provider.canEdit) View.VISIBLE else View.GONE
        settingsUi.showOfficialProviderHelp(officialProviderHelp(provider)) { url ->
            val destination = Uri.parse(url)
            if (destination.scheme != "https") return@showOfficialProviderHelp
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, destination).addCategory(Intent.CATEGORY_BROWSABLE)) }
                .onFailure { showMoonNotice(getString(R.string.moon_profile_link_error)) }
        }
        settingsUi.apiKey.setHint(if (hasKey) R.string.moon_profile_keep_key else R.string.moon_profile_enter_key)
        settingsUi.save.visibility = if (provider.canEdit) View.VISIBLE else View.GONE
        settingsUi.clear.visibility = if (saved != null) View.VISIBLE else View.GONE
        settingsUi.verifyProfile.visibility = if (hasKey) View.VISIBLE else View.GONE
        settingsUi.activateProfile.visibility = if (hasKey && saved?.id != active?.id) View.VISIBLE else View.GONE
        settingsUi.useLocal.visibility = if (active != null) View.VISIBLE else View.GONE
        refreshProviderStatus()
        updateDirectSummary()
    }

    private fun activateImageProfile(profile: MoonApiProfile?) {
        if (profile != null && providerDraftDirty()) {
            showMoonNotice(getString(R.string.moon_profile_save_first)); return
        }
        fun apply() {
            if (runCatching { imageProfiles.activate(profile?.id, profile?.version) }.getOrDefault(false)) {
                syncActiveImageProfile()
                loadSettingsProfile(profile)
                updateBudgetIndicator()
                updateSettingsContent()
            } else showMoonNotice(getString(R.string.moon_profile_storage_error))
        }
        if (profile == null && providerDraftDirty()) {
            confirmDiscardProviderDraft { activateImageProfile(null) }
        } else if (profile == null) apply() else {
            AlertDialog.Builder(this).setTitle(getString(R.string.moon_profile_use_title, profile.draft.alias))
                .setMessage(getString(R.string.moon_profile_use_notice, profile.draft.provider.displayName, profile.draft.model))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.moon_profile_use) { _, _ -> apply() }
                .showMoonConfirmation(this, forceModern = true)
        }
    }

    private fun removeImageProfile() {
        val profile = settingsProfile ?: run { showMoonNotice(MoonI18n.tr(this, "尚未选择 API 配置。先在上方选择或新增配置，再验证连接。"), Toast.LENGTH_LONG); return }
        AlertDialog.Builder(this).setTitle(getString(R.string.moon_profile_remove_title, profile.draft.alias))
            .setMessage(R.string.moon_profile_remove_notice)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.moon_profile_remove) { _, _ ->
                if (runCatching { imageProfiles.remove(profile.id, profile.editVersion) }.getOrDefault(false)) {
                    if (profile.id == MoonApiProfiles.legacyId(profile.draft.provider))
                        runCatching { keyStore.clear(profile.draft.provider) }
                    syncActiveImageProfile()
                    loadSettingsProfile(activeImageProfile())
                    updateBudgetIndicator()
                    updateSettingsContent()
                } else showMoonNotice(getString(R.string.moon_profile_storage_error))
            }.showMoonConfirmation(this, forceModern = true)
    }

    private fun verifyImageProfile() {
        val profile = settingsProfile ?: run { showMoonNotice(MoonI18n.tr(this, "尚未选择 API 配置。先在上方选择或新增配置，再验证连接。"), Toast.LENGTH_LONG); return }
        if (profile.id in pendingProfileProbes) return
        if (providerDraftDirty()) { showMoonNotice(getString(R.string.moon_profile_save_first)); return }
        if (!MoonImageConnectionProbe.supports(profile.draft.provider)) {
            val recorded = runCatching {
                imageProfiles.beginProbe(profile.id, profile.version)?.let {
                    imageProfiles.finishProbe(it, MoonApiSignal.NO_FREE_PROBE)
                }
            }.getOrNull() == true
            if (recorded) refreshProviderStatus()
            else showMoonNotice(getString(R.string.moon_profile_storage_error))
            return
        }
        val probe = runCatching { imageProfiles.beginProbe(profile.id, profile.version) }.getOrNull()
            ?: run { showMoonNotice(getString(R.string.moon_profile_storage_error)); return }
        pendingProfileProbes.add(profile.id)
        refreshProviderStatus()
        profileProbeExecutor.execute {
            val signal = runCatching {
                imageProfiles.claim(probe.ticket)?.let(MoonImageConnectionProbe::run)
                    ?: MoonApiSignal.CREDENTIAL_REJECTED
            }.getOrDefault(MoonApiSignal.NETWORK_UNAVAILABLE)
            val recorded = runCatching { imageProfiles.finishProbe(probe, signal) }.getOrDefault(false)
            runOnUiThread {
                pendingProfileProbes.remove(profile.id)
                if (!isDestroyed && !isFinishing && settingsOpen && settingsUi.page == MoonSettingsPanel.Page.SERVICE) {
                    refreshProviderStatus()
                    if (!recorded && settingsProfile?.id == profile.id && settingsProfile?.version == profile.version)
                        showMoonNotice(getString(R.string.moon_profile_storage_error))
                }
            }
        }
    }

    private fun refreshGradeLabels() {
        val default = gradePresets.selectedOrNull()
        val defaultTitle = default?.let { recipeTitle(it, gradePresets.archive) }
            ?: recipeCopy("未选默认方案")
        val flow = currentCaptureFlow()
        renderCaptureChoices(defaultTitle, flow)
        updateDirectSummary()
        val detail = when (flow.kind) {
            CaptureFlow.Kind.AUTO -> "拍摄后上传副本 · 原片保存在本机"
            CaptureFlow.Kind.MANUAL -> "拍照不上传"
            CaptureFlow.Kind.LOCAL -> "离线处理 · AI 自动冲洗暂停"
            CaptureFlow.Kind.ULTRA -> "仅保存原片，不上传"
            CaptureFlow.Kind.LIMIT -> "本次只保存原片"
            CaptureFlow.Kind.ORIGINAL -> "拍照不上传 · 尚未配置 AI"
        }
        if (settingsUiBuilt) {
            settingsUi.captureState(flow.kind.heading, detail)
            settingsUi.presets.note(defaultTitle)
        }
    }

    private fun showLaunchModeOptions() {
        val choices = MoonLaunchMode.entries
        val selected = MoonLaunchMode.fromName(framePrefs.getString(MoonLaunchMode.PREF, null))
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "启动模式"))
            .setSingleChoiceItems(choices.map { it.label }.toTypedArray(), choices.indexOf(selected)) { dialog, index ->
                framePrefs.edit().putString(MoonLaunchMode.PREF, choices[index].name)
                    .putInt(MoonLaunchMode.LAST_MODE, cameraMode()).apply()
                refreshCameraSettingLabels()
                dialog.dismiss()
            }.setNegativeButton(MoonI18n.tr(this, "取消"), null).showMoonConfirmation(this, forceModern = true)
    }

    private fun aiDirectResolution(): MoonAiDirectResolution =
        MoonAiDirectResolution.fromLongEdge(framePrefs.getInt(MoonAiDirectResolution.PREF, 1024))

    private fun showAiDirectResolutionOptions() {
        val choices = MoonAiDirectResolution.entries
        AlertDialog.Builder(this).setTitle(R.string.moon_ai_direct_resolution_title)
            .setSingleChoiceItems(choices.map { it.label }.toTypedArray(),
                choices.indexOf(aiDirectResolution())) { dialog, index ->
                val selected = choices[index]
                framePrefs.edit().putInt(MoonAiDirectResolution.PREF, selected.longEdge).apply()
                settingsUi.aiDirectResolution.value(selected.label)
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).showMoonConfirmation(this, forceModern = true)
    }

    private fun refreshCameraSettingLabels() {
        if (!settingsUiBuilt) return
        val videoInfo = if (videoMode) camera?.cameraInfo else null
        val videoPreference = videoInfo?.let(::preferredVideoEntries)
        val appliedSpec = selectedVideoSpec.takeIf { videoMode && videoInfo != null }
        val videoSize = appliedSpec?.let { videoQualities[it.quality] } ?: videoPreference?.first
        val videoRate = appliedSpec?.fps
        settingsUi.videoQuality.value(videoSize?.let { stored ->
            val size = VideoLowRatePolicy.displayQuality(stored)
            if (videoRate != null) "$size · $videoRate 帧" else "$size · 自动帧率"
        }.orEmpty())
        settingsUi.launchMode.value(MoonLaunchMode.fromName(framePrefs.getString(MoonLaunchMode.PREF, null)).label)
        val look = when (photoLook) { PhotoLook.COLOR -> "彩色"; PhotoLook.BLACK_AND_WHITE -> "黑白"; PhotoLook.PORTRAIT -> "人像" }
        settingsUi.look.value(look)
        val resolution = if (captureProfile.requestsHighResolution && standardResolutionOnly) "（已回退）" else ""
        settingsUi.quality.value(captureProfile.label + resolution)
        settingsUi.aiDirectResolution.value(aiDirectResolution().label)
        refreshUltraSettingsRow()
        settingsUi.film.value(photoFilm()?.label ?: "关闭")
        settingsUi.device.value(if (manualTuning == null) "自动识别" else deviceTuning.label)
        settingsUi.retroSound.value(if (retroSoundsEnabled()) "开启" else "关闭")
        settingsUi.grid.value(compositionGrid.label)
    }

    private fun refreshCloudRows() {
        if (!settingsUiBuilt) { updateDirectSummary(); return }
        val on = MoonCloud.enabled(this)
        settingsUi.cloudMode.value(if (on) "开启" else "关闭")
        settingsUi.cloudMode.note(if (on) "成片由官方暗房处理，原片保留" else "仅本地滤镜，不扣点")
        settingsUi.cloudBalance.value(MoonCloud.cachedPoints(this)?.let { "$it 点" } ?: "未查")
        settingsUi.cloudModel.value("${MoonI18n.tr(this, MoonCloud.model(this).label)} · ${MoonCloud.resolution(this)}")
        settingsUi.cloudModel.note(MoonI18n.tr(this, "每张扣 ${MoonCloud.pointsFor(this)} 点 · ") + MoonI18n.tr(this, MoonCloud.etaText(MoonCloud.model(this).id)))
        settingsUi.service.note(if (on) MoonI18n.tr(this, "官方冲洗") + " · " + MoonI18n.tr(this, MoonCloud.model(this).label)
            else activeImageProfile()?.draft?.alias ?: getString(R.string.moon_profile_local))
        updateDirectSummary()
    }

    private fun toggleCloudMode() {
        val next = !MoonCloud.enabled(this)
        if (next && !MoonCloud.introSeen(this)) {
            AlertDialog.Builder(this)
                .setTitle(MoonI18n.tr(this, "官方冲洗"))
                .setMessage(
                    MoonI18n.tr(this, "无需配置 API，按点数计费。Moon 账号确认邮箱后发 10 点体验额度（同一设备一次），点数与提示词方案随账号保存。\n\n") +
                        MoonI18n.tr(this, "计费：快速冲洗约 25 秒、1 点/张（默认）；精修冲洗约 1 分钟，1K 为 1 点、2K 为 2 点、4K 为 3 点；备用冲洗 2 点。冲洗失败自动退回，点数长期有效。\n\n") +
                        MoonI18n.tr(this, "每张照片仍经确认才发送。确认后照片副本发到 moon.oblivia.cc，由服务器转发给上游生图服务商（原图副本在上游保留 72 小时）；成片在服务器保留 7 天方便取回，过期自动删除。原片不覆盖。")
                )
                .setNegativeButton(MoonI18n.tr(this, "取消"), null)
                .setPositiveButton(MoonI18n.tr(this, "开启")) { _, _ ->
                    MoonCloud.markIntroSeen(this)
                    enableCloudMode()
                }
                .showMoonConfirmation(this, forceModern = true)
            return
        }
        if (next) enableCloudMode() else {
            MoonCloud.setEnabled(this, false)
            refreshCloudRows()
            showMoonNotice(MoonI18n.tr(this, "官方冲洗已关闭。"), Toast.LENGTH_SHORT)
        }
    }

    private fun enableCloudMode() {
        MoonCloud.setEnabled(this, true)
        refreshCloudRows()
        showMoonNotice(MoonI18n.tr(this, "官方冲洗已开启，正在查询点数"), Toast.LENGTH_SHORT)
        refreshCloudBalance(showNotice = true)
    }

    private fun refreshCloudBalance(showNotice: Boolean) {
        settingsUi.cloudBalance.value("查询中…")
        galleryExecutor.execute {
            val result = runCatching { MoonCloud.fetchBalance(this) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                refreshCloudRows()
                if (showNotice) result.fold(
                    onSuccess = { showMoonNotice(MoonI18n.tr(this, "剩余 $it 点"), Toast.LENGTH_SHORT) },
                    onFailure = {
                        if (it is MoonCloud.AuthExpiredException) confirmCloudReregister()
                        else showMoonNotice(it.message ?: "未能查询点数，请检查网络。", Toast.LENGTH_LONG)
                    }
                )
            }
        }
    }

    private fun chooseCloudModel() {
        // Tier cards + resolution chips (Otto 2026-12-21): high
        // resolution stays selectable, but never as six wrapping
        // radio lines. Picking a tier/resolution applies immediately.
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val dark = !MoonAppearance.isDay(this)
        val ink = if (dark) 0xFFF2EFE9.toInt() else 0xFF1C1A17.toInt()
        val sub = if (dark) 0xFF9B968C.toInt() else 0xFF6E6A61.toInt()
        val cardBg = if (dark) 0xFF1E1C19.toInt() else 0xFFF4F1EA.toInt()
        val accent = if (dark) 0xFFFFFFFF.toInt() else 0xFF111111.toInt()
        val accentInk = if (dark) 0xFF0A0A0A.toInt() else 0xFFFFFFFF.toInt()
        var selectedModel = MoonCloud.model(this)
        var selectedRes = MoonCloud.resolution(this)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val tierViews = mutableListOf<android.view.View>()
        val chipRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(2), dp(16), dp(10))
        }
        fun rounded(bg: Int, stroke: Int): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(bg)
                setStroke(dp(1), stroke)
            }
        fun renderChips() {
            chipRow.removeAllViews()
            if (selectedModel.resolutions.size <= 1) {
                chipRow.visibility = android.view.View.GONE
                return
            }
            chipRow.visibility = android.view.View.VISIBLE
            selectedModel.resolutions.forEach { res ->
                val active = res == selectedRes
                chipRow.addView(android.widget.TextView(this).apply {
                    text = res + " · " + selectedModel.points[res] + " 点"
                    textSize = 12f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(if (active) accentInk else ink)
                    background = rounded(
                        if (active) accent else cardBg,
                        if (active) accent else sub)
                    setPadding(dp(14), dp(7), dp(14), dp(7))
                    setOnClickListener {
                        selectedRes = res
                        MoonCloud.select(this@MainActivity, selectedModel, res)
                        refreshCloudRows()
                        renderChips()
                    }
                }, android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) })
            }
        }
        fun renderTiers() {
            tierViews.forEachIndexed { i, view ->
                val active = MoonCloud.MODELS[i].id == selectedModel.id
                view.background = rounded(cardBg, if (active) accent else sub)
                (view as android.widget.LinearLayout).getChildAt(0).let {
                    (it as android.widget.TextView).setTextColor(if (active) accent else sub)
                    it.text = if (active) "●" else "○"
                }
            }
            renderChips()
        }
        MoonCloud.MODELS.forEach { model ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true
                setOnClickListener {
                    selectedModel = model
                    if (selectedRes !in model.resolutions) {
                        selectedRes = if ("1K" in model.resolutions) "1K"
                            else model.resolutions.first()
                    }
                    MoonCloud.select(this@MainActivity, model, selectedRes)
                    refreshCloudRows()
                    renderTiers()
                }
            }
            row.addView(android.widget.TextView(this).apply {
                textSize = 14f
                setPadding(0, 0, dp(12), 0)
            })
            row.addView(android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(android.widget.TextView(this@MainActivity).apply {
                    text = MoonI18n.tr(this@MainActivity, model.label)
                    textSize = 14f
                    setTextColor(ink)
                })
                addView(android.widget.TextView(this@MainActivity).apply {
                    text = when (model.id) {
                        "nano-banana-2-lite" -> "约 25 秒出图 · 1 点/张"
                        "nano-banana-2.1" -> "约 1 分钟，细节更好 · 按分辨率扣点"
                        else -> "约 25 秒 · 2 点/张"
                    }
                    textSize = 12f
                    setTextColor(sub)
                })
            })
            root.addView(row, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
            tierViews += row
        }
        root.addView(chipRow)
        renderTiers()
        AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "冲洗方式")).setView(root)
            .setPositiveButton(MoonI18n.tr(this, "完成"), null)
            .showMoonConfirmation(this, forceModern = true)
    }
    private fun updateSettingsContent() {
        refreshCameraSettingLabels()
        updateProviderSettings()
        refreshCloudRows()
        refreshGradeLabels()
        settingsUi.theme(MoonAppearance.choice(this))
        settingsUi.cameraStyle(retroChrome)
        updateCostSummary()
    }

    private fun updateCostSummary() {
        val count = budgetStore.snapshot().completedShots
        val estimate = budgetStore.completedEstimatedUsd()
        settingsUi.usage.value("本月 $count 张")
        settingsUi.count.value(resources.getQuantityString(R.plurals.moon_photo_count, count.toInt(), count))
        settingsUi.cost.value(estimate?.let { "$${formatUsd(it)}" } ?: "—")
        settingsUi.cost.note(if (estimate == null) "部分服务未提供本机估算" else "")
    }

    private fun saveSettings() {
        val provider = settingsProvider
        val model = settingsModel ?: return
        val keyValue = settingsUi.apiKey.text.toString().trim()
        val alias = settingsUi.profileAlias.text.toString().trim()
        val workspace = settingsUi.workspaceId.text.toString().trim().takeIf { provider.requiresWorkspace }
        val saved = settingsProfile
        if (!provider.canEdit) return
        if (alias.isBlank() || alias.length > 60 || alias.any(Char::isISOControl)) {
            settingsUi.profileAlias.error = getString(R.string.moon_profile_alias_error); return
        }
        if (provider.requiresWorkspace && !ImageProvider.validWorkspaceId(workspace.orEmpty())) {
            settingsUi.workspaceId.error = getString(R.string.moon_profile_workspace_error); return
        }
        if ((keyValue.isEmpty() && saved?.hasStoredKey != true) ||
            (keyValue.isNotEmpty() && (keyValue.length !in 12..4096 || keyValue.any { it.isWhitespace() || it.isISOControl() } ||
                (provider == ImageProvider.OPENAI && !keyValue.startsWith("sk-"))))) {
            settingsUi.apiKey.error = getString(R.string.moon_profile_key_error); return
        }
        val draft = MoonApiProfileDraft(alias, provider, model, workspace)
        val updated = runCatching {
            val replacement = keyValue.takeIf(String::isNotEmpty)?.let(::MoonApiSecret)
            if (saved == null) imageProfiles.add(draft, requireNotNull(replacement))
            else imageProfiles.edit(saved.id, saved.editVersion, draft, replacement)
        }.getOrNull()
        if (updated == null) {
            showMoonNotice(getString(R.string.moon_profile_storage_error)); return
        }
        syncActiveImageProfile()
        loadSettingsProfile(updated)
        updateBudgetIndicator()
        updateSettingsContent()
        settingsUi.apiKey.clearFocus()
        playHaptic(HapticCue.CONFIRM)
        showMoonNotice(getString(R.string.moon_profile_saved_notice), Toast.LENGTH_SHORT)
    }

    private fun budgetMonthLabel(monthKey: String): String = runCatching {
        val month = YearMonth.parse(monthKey)
        when (MoonI18n.lang(this)) {
            "zh" -> "${month.year} 年 ${month.monthValue} 月"
            "fr" -> month.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.FRENCH))
            "ja" -> "${month.year}年${month.monthValue}月"
            else -> month.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))
        }
    }.getOrDefault(monthKey)

    private fun formatUsd(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun renderCaptureChoices(presetTitle: String, flow: CaptureFlow) {
        val activeLocal = flow.kind == CaptureFlow.Kind.LOCAL
        val activeAi = flow.kind == CaptureFlow.Kind.AUTO
        val filmLabel = if (flow.kind == CaptureFlow.Kind.ULTRA && photoFilm() != null) "暂不应用"
            else photoFilm()?.label ?: "选滤镜"
        binding.quickLocalFilmButton.apply {
            isSelected = activeLocal
            tooltipText = "本地滤镜 · $filmLabel"
            contentDescription = MoonI18n.tr(this, "本地滤镜：$filmLabel，不联网")
        }
        binding.quickPresetButton.apply {
            isSelected = activeAi
            tooltipText = "${flow.aiCaption} · $presetTitle"
            contentDescription = "${flow.aiCaption}：$presetTitle。${flow.kind.heading}"
        }
    }

    private fun updateBudgetIndicator() {
        val flow = currentCaptureFlow()
        renderCaptureChoices(gradePresets.selectedOrNull()?.let { recipeTitle(it, gradePresets.archive) }
            ?: recipeCopy("未选默认方案"), flow)
        if (settingsOpen) updateCostSummary()
    }

    private fun showQueueOverview() {
        android.util.Log.i("MoonPerf", "queue open")
        // 进任务页顺带触发一轮自动恢复（暂停任务全自动恢复，1.5.21）。
        runCatching { GenerationWorkScheduler.enqueue(this) }
        if (generationQueuePanel?.isShowing == true) {
            refreshOpenGenerationQueue?.invoke()
            return
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f).toInt(), dp(8f).toInt(), dp(18f).toInt(), dp(12f).toInt())
        }
        val scroll = ScrollView(this).apply { addView(body) }
        val panel = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "冲洗进度")).setView(scroll).setNegativeButton(MoonI18n.tr(this, "关闭"), null).create()
        var rendered: List<PendingGeneration>? = null
        var completionRendered = false
        fun renderQueue() {
            val jobs = generationStore.list().sortedWith(compareBy<PendingGeneration> {
                when (it.status) {
                    GenerationStatus.PROCESSING -> 0
                    GenerationStatus.READY_TO_SAVE -> 1
                    GenerationStatus.QUEUED -> 2
                    GenerationStatus.PAUSED -> 3
                }
            }.thenBy { it.createdAt })
            if (jobs == rendered && queueSavedWhileOpen == completionRendered) return
            rendered = jobs
            completionRendered = queueSavedWhileOpen
            val scrollBeforeRefresh = scroll.scrollY
            body.removeAllViews()
            if (completionRendered) body.addView(TextView(this).apply {
                text = MoonI18n.tr(this, "新版本已保存，可在相册查看。")
                textSize = 13f
                setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            if (jobs.isEmpty() && !completionRendered) body.addView(TextView(this).apply { text = MoonI18n.tr(this, "没有进行中的在线冲洗。外部成片请从对应照片导入。"); textSize = 13f })
            val pausedCount = jobs.count { it.status == GenerationStatus.PAUSED }
            if (pausedCount > 0) body.addView(TextView(this).apply {
                text = MoonI18n.tr(this, "全部重试（$pausedCount）")
                textSize = 15f
                gravity = Gravity.CENTER
                minHeight = dp(48f).toInt()
                setPadding(0, dp(10f).toInt(), 0, dp(10f).toInt())
                setOnClickListener {
                    val (queued, skipped) = generationStore.prepareRetryAllPaused()
                    if (queued > 0) runCatching { GenerationWorkScheduler.enqueue(this@MainActivity) }
                    val skipNote = if (skipped.isEmpty()) ""
                        else "；跳过 " + skipped.entries.joinToString("、") { "${it.value} 条（${it.key}）" }
                    showMoonNotice(
                        if (queued > 0) "已排队恢复 $queued 条暂停冲洗$skipNote。"
                        else "没有可自动重试的暂停任务$skipNote。",
                        Toast.LENGTH_LONG)
                    rendered = null
                    renderQueue()
                }
            })
            jobs.forEach { job ->
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    minimumHeight = dp(65f).toInt()
                    setPadding(0, dp(7f).toInt(), 0, dp(7f).toInt())
                }
                item.addView(TextView(this).apply { text = "${job.statusLabelWithElapsed(this@MainActivity)} · ${jobTitle(job)}"; textSize = 14f })
                item.addView(TextView(this).apply {
                    text = MoonI18n.tr(this@MainActivity, when (job.status) {
                        GenerationStatus.PROCESSING -> "正在处理 · ${jobServiceLabel(this@MainActivity, job)}"
                        GenerationStatus.READY_TO_SAVE -> if (job.resultWidth > 0)
                            "正在另存为新版本 · 实际 ${job.resultWidth}×${job.resultHeight}"
                        else "正在另存为新版本"
                        GenerationStatus.QUEUED -> "等待联网或可用冲洗名额 · ${jobServiceLabel(this@MainActivity, job)}"
                        GenerationStatus.PAUSED -> job.lastError?.takeIf { it.isNotBlank() }?.take(200) ?: "旧任务未记录具体原因"
                    })
                    textSize = 11.5f; setTextColor(getColor(R.color.muted_white))
                })
                if (job.status == GenerationStatus.PAUSED) item.addView(TextView(this).apply {
                    text = MoonI18n.tr(this, "查看详情与重试 · #${job.id.takeLast(6)}")
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48f).toInt()
                    setOnClickListener {
                        val live = generationStore.find(job.id)
                        if (live?.status == GenerationStatus.PAUSED) {
                            panel.dismiss()
                            showPausedJob(live)
                        } else renderQueue()
                    }
                })
                if (job.status == GenerationStatus.QUEUED) item.addView(TextView(this).apply {
                    text = MoonI18n.tr(this, "取消排队"); gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48f).toInt()
                    setOnClickListener {
                        val live = generationStore.find(job.id)
                        if (live != null && live.isCloud && !live.cloudJobId.isNullOrBlank()) {
                            // Already submitted and charged server-side (e.g.
                            // requeued after a process kill): removing the
                            // local row would orphan the paid result.
                            showMoonNotice(MoonI18n.tr(this, "这张已提交到服务器并扣点，取消不了。等它出图，或完成后在任务里取结果。"), Toast.LENGTH_LONG)
                        } else if (!deletePendingGeneration(job, queuedOnly = true)) {
                            showMoonNotice(MoonI18n.tr(this, "任务已开始，未取消。"), Toast.LENGTH_SHORT)
                        }
                        renderQueue()
                    }
                })
                item.addView(TextView(this).apply {
                    text = MoonI18n.t(this@MainActivity, "举报此成片", "Report this image")
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48f).toInt()
                    setOnClickListener { showReportContent(job.cloudJobId ?: job.id, jobTitle(job)) }
                })
                body.addView(item)
            }
            if (scrollBeforeRefresh > 0) {
                scroll.post {
                    if (panel.isShowing) scroll.scrollTo(0, scrollBeforeRefresh.coerceAtMost((body.height - scroll.height).coerceAtLeast(0)))
                }
            }
        }
        queueSavedWhileOpen = false
        generationQueuePanel = panel
        refreshOpenGenerationQueue = ::renderQueue
        panel.setOnDismissListener {
            if (generationQueuePanel === panel) {
                generationQueuePanel = null
                refreshOpenGenerationQueue = null
            }
        }
        renderQueue()
        panel.show()
        panel.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun showCameraPermissionError() {
        playHaptic(HapticCue.REJECT)
        val dialog = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "相机权限未开启"))
            .setMessage(MoonI18n.tr(this, "开启权限后可继续拍摄；相册不需要开启相机权限。"))
            .setNeutralButton(MoonI18n.tr(this, "去相册")) { _, _ -> openPhotoLibrary() }
            .setNegativeButton(MoonI18n.tr(this, "稍后"), null)
        if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            dialog.setPositiveButton(MoonI18n.tr(this, "允许相机")) { _, _ -> permissionLauncher.launch(Manifest.permission.CAMERA) }
        } else {
            dialog.setPositiveButton(MoonI18n.tr(this, "打开系统设置")) { _, _ ->
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null))) }
                    .onFailure { showMoonNotice(MoonI18n.tr(this, "请在系统应用设置中开启 Moon 的相机权限"), Toast.LENGTH_LONG) }
            }
        }
        dialog.showMoonConfirmation(this, forceModern = settingsOpen)
    }

    private fun showError(title: String, message: String) {
        playHaptic(HapticCue.REJECT)
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(MoonI18n.tr(this, "确定"), null).showMoonConfirmation(this, forceModern = settingsOpen)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_LIGHT -> updateNightExtensionForLux(event.values.firstOrNull() ?: return)
            Sensor.TYPE_ROTATION_VECTOR -> {
                val deviceMatrix = FloatArray(9)
                val screenMatrix = FloatArray(9)
                val orientation = FloatArray(3)
                SensorManager.getRotationMatrixFromVector(deviceMatrix, event.values)
                val (axisX, axisY) = when (binding.previewView.display?.rotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(deviceMatrix, axisX, axisY, screenMatrix)
                SensorManager.getOrientation(screenMatrix, orientation)
                binding.shutterLevel.updateLevel(
                    roll = Math.toDegrees(orientation[2].toDouble()).toFloat(),
                    deviceX = screenMatrix[6],
                    deviceY = screenMatrix[7],
                    deviceZ = screenMatrix[8]
                )
            }
        }
    }

    private var nightAvailableCache: Boolean? = null
    private fun updateNightExtensionForLux(lux: Float) {
        if (captureProfile != OriginalCaptureProfile.AUTO || videoMode || recording != null) return
        val manager = extensionsManager ?: return
        val selector = if (usingFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val nightAvailable = nightAvailableCache ?: runCatching {
            manager.isExtensionAvailable(selector, ExtensionMode.NIGHT)
        }.getOrDefault(false).also { nightAvailableCache = it }
        if (!nightAvailable) return
        val shouldUseNight = if (nightExtensionRequested) {
            lux < NIGHT_EXIT_LUX
        } else {
            lux < NIGHT_ENTER_LUX
        }
        if (shouldUseNight == nightExtensionRequested) {
            pendingNightExtension = null
            binding.root.removeCallbacks(applyPendingNightExtension)
            return
        }
        if (SystemClock.elapsedRealtime() - lastNightExtensionSwitchMs < NIGHT_SWITCH_COOLDOWN_MS) {
            return
        }
        if (pendingNightExtension == shouldUseNight) return
        pendingNightExtension = shouldUseNight
        binding.root.removeCallbacks(applyPendingNightExtension)
        binding.root.postDelayed(applyPendingNightExtension, NIGHT_SWITCH_DELAY_MS)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDestroy() {
        stopDirectorOneShot()
        directorSpeech?.close()
        directorSpeech = null
        systemVideoDialog?.dismiss()
        generationQueuePanel?.dismiss()
        if (cameraSoundsDelegate.isInitialized()) cameraSounds?.release()
        cameraExecutor.shutdown()
        directorStream?.clearAnalyzer()
        directorLivePose?.setRequest(0L)
        binding.previewView.removeCallbacks(expireDirectorPose)
        directorExecutor.shutdown()
        profileProbeExecutor.shutdownNow()
        filmExecutor.shutdown()
        qualityExecutor.shutdownNow()
        galleryExecutor.shutdownNow()
        clearTimelineTiles()
        previews.close()
        super.onDestroy()
    }
}
