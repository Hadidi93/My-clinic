package com.myclinic.app.data.export

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.myclinic.app.data.prescription.PaperAlign
import com.myclinic.app.data.prescription.PaperCanvas
import com.myclinic.app.data.prescription.PaperPdfWriter
import com.myclinic.app.data.prescription.PaperText
import com.myclinic.app.data.prescription.PrescriptionLayout
import com.myclinic.app.ui.files.toByteArray
import com.myclinic.app.ui.files.toNSData
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSAttributedString
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.NSMutableParagraphStyle
import platform.UIKit.NSParagraphStyleAttributeName
import platform.UIKit.NSStringDrawingUsesLineFragmentOrigin
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.NSTextAlignmentLeft
import platform.UIKit.NSTextAlignmentRight
import platform.UIKit.NSWritingDirectionLeftToRight
import platform.UIKit.NSWritingDirectionRightToLeft
import platform.UIKit.UIBezierPath
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIGraphicsPDFRenderer
import platform.UIKit.UIGraphicsPDFRendererContext
import platform.UIKit.UIGraphicsPDFRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.boundingRectWithSize
import platform.UIKit.drawWithRect
import kotlin.math.ceil
import kotlin.uuid.Uuid

/** iPhone's A5 PDF writer for prescriptions. */
@OptIn(ExperimentalForeignApi::class)
class IosPaperPdfWriter : PaperPdfWriter {

    override suspend fun render(draw: (PaperCanvas) -> Unit): ByteArray = withContext(Dispatchers.Default) {
        val bounds = CGRectMake(0.0, 0.0, PrescriptionLayout.PAGE_W.toDouble(), PrescriptionLayout.PAGE_H.toDouble())
        UIGraphicsPDFRenderer(bounds = bounds, format = UIGraphicsPDFRendererFormat())
            .PDFDataWithActions { context -> if (context != null) draw(Pages(context)) }
            .toByteArray()
    }

    override suspend fun save(bytes: ByteArray, title: String): ExportedFile = withContext(Dispatchers.Default) {
        val path = "${exportsDir()}/${Uuid.random()}.pdf"
        bytes.toNSData().writeToFile(path, atomically = true)
        ExportedFile(path, "application/pdf", title)
    }

    private class Pages(private val context: UIGraphicsPDFRendererContext) : PaperCanvas {
        override fun newPage() = context.beginPage()

        private fun attributed(text: String, style: PaperText): NSAttributedString {
            val size = style.size.toDouble()
            val paragraph = NSMutableParagraphStyle().apply {
                setAlignment(
                    when (style.align) {
                        PaperAlign.LEFT -> NSTextAlignmentLeft
                        PaperAlign.CENTER -> NSTextAlignmentCenter
                        PaperAlign.RIGHT -> NSTextAlignmentRight
                    },
                )
                setBaseWritingDirection(if (style.rtl) NSWritingDirectionRightToLeft else NSWritingDirectionLeftToRight)
            }
            return NSAttributedString.create(
                string = text,
                attributes = mapOf<Any?, Any?>(
                    NSFontAttributeName to if (style.bold) UIFont.boldSystemFontOfSize(size) else UIFont.systemFontOfSize(size),
                    NSForegroundColorAttributeName to color(style.color),
                    NSParagraphStyleAttributeName to paragraph,
                ),
            )
        }

        override fun textHeight(text: String, width: Float, style: PaperText): Float =
            ceil(
                attributed(text, style).boundingRectWithSize(
                    CGSizeMake(width.toDouble(), 100_000.0), NSStringDrawingUsesLineFragmentOrigin, null,
                ).useContents { size.height },
            ).toFloat()

        override fun text(text: String, x: Float, y: Float, width: Float, style: PaperText) {
            val height = textHeight(text, width, style).toDouble() + 1.0
            attributed(text, style).drawWithRect(
                CGRectMake(x.toDouble(), y.toDouble(), width.toDouble(), height), NSStringDrawingUsesLineFragmentOrigin, null,
            )
        }

        override fun rect(x: Float, y: Float, width: Float, height: Float, color: Long) {
            color(color).setFill()
            UIBezierPath.bezierPathWithRect(CGRectMake(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble())).fill()
        }

        /** All lines on the paper are level, so a thin box draws them exactly. */
        override fun line(x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, color: Long) =
            rect(minOf(x1, x2), y1 - thickness / 2, kotlin.math.abs(x2 - x1), thickness, color)

        override fun image(image: ImageBitmap, x: Float, y: Float, width: Float, height: Float) {
            // PNG keeps the see-through background of logos and signatures.
            val png = Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG, 100) ?: return
            UIImage(data = png.bytes.toNSData()).drawInRect(CGRectMake(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble()))
        }

        private fun color(argb: Long): UIColor = UIColor.colorWithRed(
            ((argb shr 16) and 0xFF) / 255.0, ((argb shr 8) and 0xFF) / 255.0, (argb and 0xFF) / 255.0, ((argb shr 24) and 0xFF) / 255.0,
        )
    }
}
