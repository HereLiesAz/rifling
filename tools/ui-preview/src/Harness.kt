import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.azzahid.jezail.ui.design.RiflingTheme
import compose.conveyance.ConveyMotionPolicy
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Violations reported by Convey while rendering; the preview prints them so a design-rule problem is seen before CI. */
val violations = mutableListOf<String>()

/** Render [content] inside the app theme to build/png/[name].png, after letting animations settle. */
fun renderPng(name: String, width: Int = 400, height: Int = 800, scale: Float = 2f, content: @Composable () -> Unit) {
    val scene = ImageComposeScene(width = width * scale.toInt(), height = height * scale.toInt(), density = Density(scale)) {
        RiflingTheme(strict = false, onViolation = { violations += "$name: $it" }, motionPolicy = ConveyMotionPolicy.Full) { content() }
    }
    var t = 0L
    var frame = scene.render(t)
    repeat(120) { t += 16_000_000L; frame = scene.render(t) }
    File("build/png").mkdirs()
    File("build/png/$name.png").writeBytes(frame.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    scene.close()
    println("rendered $name")
}
