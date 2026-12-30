package app.navimuse.ui.components

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * [text] as a QR code, black on white (as cameras read best), at most [size] across. Every square
 * is the same whole number of pixels, with the full white margin scanners look for around them.
 */
@Composable
fun QrCode(text: String, size: Dp, modifier: Modifier = Modifier) {
    val bitmap = remember(text) { qrBitmap(text) }
    val across = with(LocalDensity.current) { (size.roundToPx() / bitmap.width).coerceAtLeast(1).times(bitmap.width).toDp() }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(Color.White)) {
        // Each module a crisp square, not smoothed.
        Image(bitmap.asImageBitmap(), contentDescription = "QR code", modifier = Modifier.size(across), filterQuality = FilterQuality.None)
    }
}

/** The biggest a code can be on a page with 20 dp at each side. */
@Composable
fun pageQrSize(): Dp = (LocalConfiguration.current.screenWidthDp - 40).coerceAtMost(400).dp

/** One pixel a module, with the white margin of 4 around it. */
fun qrBitmap(text: String): Bitmap {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 4, EncodeHintType.CHARACTER_SET to "UTF-8")
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val pixels = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
}

/** Opens the camera to scan a QR code; [onScanned] gets what it says (nothing if cancelled). */
@Composable
fun rememberQrScanner(prompt: String, onScanned: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(onScanned) }
    return {
        launcher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(prompt)
                .setBeepEnabled(false)
                // Slower for each picture, but reads fine codes off a screen better.
                .addExtra("TRY_HARDER", true)
                .setOrientationLocked(false),
        )
    }
}
