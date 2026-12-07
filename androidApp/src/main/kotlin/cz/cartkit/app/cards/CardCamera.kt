package cz.cartkit.app.cards

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cz.cartkit.app.R
import cz.cartkit.shared.card.BarcodeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun CardCamera(photo: Boolean, onScan: (List<Scan>) -> Unit, onPhoto: (File) -> Unit,
               onManual: () -> Unit, onGallery: () -> Unit,
               fallbackLabel: Int = if (photo) R.string.form_back else R.string.card_manual,
               scanFormat: BarcodeFormat? = null) {
    val activity = LocalActivity.current as ComponentActivity
    fun permitted() = ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(permitted()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var answered by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        answered = true
    }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = permitted()
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    val hasCamera = remember { activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    LaunchedEffect(hasCamera) {
        if (hasCamera && !granted && !requested) {
            requested = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }
    if (!granted || !hasCamera || failed) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (!hasCamera || failed) R.string.camera_unavailable else R.string.camera_denied))
            if (hasCamera && !granted && answered) {
                if (activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                    TextButton(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.camera_allow)) }
                } else {
                    TextButton(onClick = { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activity.packageName, null))) }) { Text(stringResource(R.string.camera_settings)) }
                }
            }
            Button(onClick = onManual) { Text(stringResource(fallbackLabel)) }
            OutlinedButton(onClick = onGallery) { Text(stringResource(R.string.card_gallery)) }
        }
        return
    }

    val previewView = remember(activity) { PreviewView(activity).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val capture = remember { ImageCapture.Builder().build() }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }
    val live by rememberUpdatedState(onScan)
    val deliverPhoto by rememberUpdatedState(onPhoto)
    val active = remember(activity, previewView, photo, scanFormat) { AtomicBoolean(true) }
    val scope = rememberCoroutineScope()
    val main = ContextCompat.getMainExecutor(activity)
    DisposableEffect(activity, previewView, photo, scanFormat) {
        active.set(true)
        val providerFuture = ProcessCameraProvider.getInstance(activity)
        val worker = Executors.newSingleThreadExecutor()
        val preview = Preview.Builder().build().apply { setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val delivered = AtomicBoolean(false)
        var bound: ProcessCameraProvider? = null
        providerFuture.addListener({
            if (active.get()) try {
                val provider = providerFuture.get()
                val selector = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                    .firstOrNull { provider.hasCamera(it) } ?: throw IllegalStateException()
                if (!photo) {
                    val scanner: BarcodeScanner = NativeScanner()
                    analysis.setAnalyzer(worker) { frame ->
                        try {
                            if (!delivered.get()) {
                                val found = scanner.scan(frame).let { scans ->
                                    if (scanFormat == null) scans else scans.filter { it.format == scanFormat }
                                }
                                if (found.isNotEmpty() && delivered.compareAndSet(false, true)) main.execute {
                                    if (active.get()) live(found)
                                }
                            }
                        } catch (_: RuntimeException) {
                            main.execute { if (active.get()) failed = true }
                        } finally { frame.close() }
                    }
                }
                bound = provider
                camera = provider.bindToLifecycle(activity, selector, preview, if (photo) capture else analysis)
            } catch (_: Exception) { failed = true }
        }, main)
        onDispose {
            active.set(false)
            analysis.clearAnalyzer()
            bound?.unbind(preview, analysis, capture)
            worker.shutdown()
        }
    }
    Column(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxWidth().weight(1f))
        if (camera?.cameraInfo?.hasFlashUnit() == true) {
            OutlinedButton(onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                Text(stringResource(if (torch) R.string.torch_off else R.string.torch_on))
            }
        }
        if (photo) Button(enabled = camera != null && !taking, onClick = {
            taking = true
            scope.launch(Dispatchers.IO) {
                val file = try { File.createTempFile("capture-", ".jpg", CardStorage.photoScratch(activity.application)) }
                catch (_: Exception) {
                    main.execute { if (active.get()) { taking = false; failed = true } }
                    return@launch
                }
                main.execute {
                    if (!active.get()) {
                        file.delete()
                        return@execute
                    }
                    fun captureFailed() {
                        file.delete()
                        taking = false
                        failed = true
                    }
                    try {
                        capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), main,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                    if (active.get()) deliverPhoto(file) else file.delete()
                                }
                                override fun onError(exception: ImageCaptureException) = captureFailed()
                            })
                    } catch (_: RuntimeException) { captureFailed() }
                }
            }
        }) { Text(stringResource(R.string.take_photo)) }
        TextButton(onClick = onManual) { Text(stringResource(R.string.form_back)) }
    }
}
