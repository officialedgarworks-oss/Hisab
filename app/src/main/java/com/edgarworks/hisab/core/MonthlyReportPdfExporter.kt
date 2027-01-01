package com.edgarworks.hisab.core

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.edgarworks.hisab.R
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates clean bilingual (English / Bengali) A4 monthly financial reports using
 * native Android [PdfDocument] and shares them securely via [FileProvider].
 */
object MonthlyReportPdfExporter {
    private const val PAGE_WIDTH_PT = 595 // A4 width in PostScript points
    private const val PAGE_HEIGHT_PT = 842 // A4 height in PostScript points
    private const val MARGIN_PT = 40f

    fun exportMonthlyReportPdf(
        context: Context,
        report: MonthlyReport,
        currencyCode: String,
        isBangla: Boolean,
        useBanglaDigits: Boolean,
        appBrandName: String = "Hisab-হিসাব",
    ): Result<File> = runCatching {
        val reportsDir = File(context.cacheDir, "reports").apply { mkdirs() }
        val safeKey = report.monthKey.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val outputFile = File(reportsDir, "Hisab_Report_$safeKey.pdf")

        val typefaceRegular = runCatching {
            if (isBangla) ResourcesCompat.getFont(context, R.font.noto_sans_bengali)
            else ResourcesCompat.getFont(context, R.font.inter_regular)
        }.getOrNull() ?: Typeface.DEFAULT

        val typefaceBold = runCatching {
            if (isBangla) ResourcesCompat.getFont(context, R.font.noto_sans_bengali_bold)
            else ResourcesCompat.getFont(context, R.font.inter_bold)
        }.getOrNull() ?: Typeface.DEFAULT_BOLD

        val document = PdfDocument()
        try {
            var pageNum = 1
            var pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT, PAGE_HEIGHT_PT, pageNum).create()
            var page = document.startPage(pageInfo)
            var canvas = page.canvas
            var y = MARGIN_PT
            val contentWidth = PAGE_WIDTH_PT - (MARGIN_PT * 2f)

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f
                color = Color.parseColor("#E2E8F0")
            }

            fun newTextPaint(sizeSp: Float, colorHex: String, bold: Boolean = false): TextPaint =
                TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor(colorHex)
                    textSize = sizeSp
                    typeface = if (bold) typefaceBold else typefaceRegular
                }

            fun drawWrappedText(
                text: String,
                x: Float,
                topY: Float,
                width: Float,
                paint: TextPaint,
                alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
            ): Float {
                val safeWidth = width.toInt().coerceAtLeast(10)
                val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, safeWidth)
                    .setAlignment(alignment)
                    .setLineSpacing(2f, 1.15f)
                    .setIncludePad(false)
                    .build()
                canvas.save()
                canvas.translate(x, topY)
                layout.draw(canvas)
                canvas.restore()
                return layout.height.toFloat()
            }

            fun startNewPageIfNeeded(neededHeight: Float) {
                if (y + neededHeight > PAGE_HEIGHT_PT - MARGIN_PT) {
                    document.finishPage(page)
                    pageNum++
                    pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT, PAGE_HEIGHT_PT, pageNum).create()
                    page = document.startPage(pageInfo)
                    canvas = page.canvas
                    y = MARGIN_PT
                }
            }

            fun fmt(minor: Long): String = MoneyMath.formatMoney(minor, currencyCode, useBanglaDigits)

            // Header Banner
            fillPaint.color = Color.parseColor("#0F766E")
            canvas.drawRoundRect(
                RectF(MARGIN_PT, y, MARGIN_PT + contentWidth, y + 74f),
                12f,
                12f,
                fillPaint,
            )
            val titlePaint = newTextPaint(18f, "#FFFFFF", bold = true)
            val subtitlePaint = newTextPaint(11f, "#CCFBF1", bold = false)
            val monthLabel = FinancialPeriodEngine.formatMonthLabel(report.year, report.monthIndex, isBangla)
            val headerTitle = if (isBangla) "$appBrandName • মাসিক রিপোর্ট" else "$appBrandName • Monthly Report"
            drawWrappedText(headerTitle, MARGIN_PT + 18f, y + 18f, contentWidth - 36f, titlePaint)
            drawWrappedText(
                "$monthLabel  •  ${report.window.startMillis.let { SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date(it)) }} – ${
                    SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date((report.window.endExclusiveMillis - 1L).coerceAtLeast(report.window.startMillis)))
                }",
                MARGIN_PT + 18f,
                y + 44f,
                contentWidth - 36f,
                subtitlePaint,
            )
            y += 94f

            // KPI Summary Grid (2x2)
            val kpiLabelPaint = newTextPaint(10f, "#64748B", bold = false)
            val incomeValuePaint = newTextPaint(15f, "#059669", bold = true)
            val expenseValuePaint = newTextPaint(15f, "#DC2626", bold = true)
            val netValuePaint = newTextPaint(15f, "#0F172A", bold = true)
            val avgValuePaint = newTextPaint(15f, "#0284C7", bold = true)

            val gap = 12f
            val cardW = (contentWidth - gap) / 2f
            val cardH = 58f
            val kpis = listOf(
                Triple(if (isBangla) "মোট আয়" else "Total Income", fmt(report.incomeMinor), incomeValuePaint),
                Triple(if (isBangla) "মোট খরচ" else "Total Expense", fmt(report.totalExpenseMinor), expenseValuePaint),
                Triple(if (isBangla) "নিট ব্যালেন্স" else "Net Flow", fmt(report.netFlowMinor), netValuePaint),
                Triple(if (isBangla) "দৈনিক গড় খরচ" else "Avg Daily Spend", fmt(report.avgDailySpendMinor), avgValuePaint),
            )

            for (row in 0 until 2) {
                for (col in 0 until 2) {
                    val idx = row * 2 + col
                    val (label, value, vPaint) = kpis[idx]
                    val left = MARGIN_PT + col * (cardW + gap)
                    val top = y + row * (cardH + gap)
                    val rect = RectF(left, top, left + cardW, top + cardH)
                    fillPaint.color = Color.parseColor("#F8FAFC")
                    canvas.drawRoundRect(rect, 8f, 8f, fillPaint)
                    canvas.drawRoundRect(rect, 8f, 8f, strokePaint)
                    drawWrappedText(label, left + 12f, top + 12f, cardW - 24f, kpiLabelPaint)
                    drawWrappedText(value, left + 12f, top + 29f, cardW - 24f, vPaint)
                }
            }
            y += (cardH * 2f) + gap + 20f

            // Meta line
            val metaPaint = newTextPaint(10f, "#475569", bold = false)
            val txCountStr = if (useBanglaDigits) MoneyMath.toBanglaDigits(report.transactionCount.toString()) else report.transactionCount.toString()
            val metaText = if (isBangla) {
                "লেনদেন সংখ্যা: $txCountStr  •  সঞ্চয়: ${fmt(report.savingsMinor)}  •  বাজেট সীমা: ${fmt(report.budgetLimitMinor)}"
            } else {
                "Transactions: $txCountStr  •  Savings: ${fmt(report.savingsMinor)}  •  Budget Limit: ${fmt(report.budgetLimitMinor)}"
            }
            y += drawWrappedText(metaText, MARGIN_PT, y, contentWidth, metaPaint) + 18f

            // Category Breakdown
            val sectionPaint = newTextPaint(13f, "#0F172A", bold = true)
            y += drawWrappedText(
                if (isBangla) "বিভাগভিত্তিক খরচ" else "Category Breakdown",
                MARGIN_PT,
                y,
                contentWidth,
                sectionPaint,
            ) + 8f

            val rowNamePaint = newTextPaint(10.5f, "#1E293B", bold = false)
            val rowAmountPaint = newTextPaint(10.5f, "#0F172A", bold = true)

            if (report.categoryBreakdown.isEmpty()) {
                y += drawWrappedText(
                    if (isBangla) "এই মাসে কোনো খরচ নথিভুক্ত নেই।" else "No expenses recorded for this month.",
                    MARGIN_PT,
                    y,
                    contentWidth,
                    kpiLabelPaint,
                ) + 16f
            } else {
                report.categoryBreakdown.forEach { slice ->
                    startNewPageIfNeeded(28f)
                    val pctWhole = slice.sharePermille / 10
                    val pctText = if (useBanglaDigits) "${MoneyMath.toBanglaDigits(pctWhole.toString())}%" else "$pctWhole%"
                    fillPaint.color = slice.colorHex.toInt()
                    canvas.drawCircle(MARGIN_PT + 6f, y + 8f, 4f, fillPaint)
                    drawWrappedText(
                        "${slice.localizedName(isBangla)} ($pctText)",
                        MARGIN_PT + 18f,
                        y + 1f,
                        contentWidth * 0.62f,
                        rowNamePaint,
                    )
                    drawWrappedText(
                        fmt(slice.amountMinor),
                        MARGIN_PT + contentWidth * 0.64f,
                        y + 1f,
                        contentWidth * 0.36f,
                        rowAmountPaint,
                        alignment = Layout.Alignment.ALIGN_OPPOSITE,
                    )
                    y += 22f
                    canvas.drawLine(MARGIN_PT, y, MARGIN_PT + contentWidth, y, strokePaint)
                    y += 6f
                }
            }

            // Recent / Key Transactions (up to 40)
            if (report.matchingTransactions.isNotEmpty()) {
                y += 14f
                startNewPageIfNeeded(44f)
                y += drawWrappedText(
                    if (isBangla) "লেনদেনের তালিকা" else "Transactions",
                    MARGIN_PT,
                    y,
                    contentWidth,
                    sectionPaint,
                ) + 8f

                val dateFmt = SimpleDateFormat("dd MMM", Locale.US)
                report.matchingTransactions.take(40).forEach { tx ->
                    startNewPageIfNeeded(28f)
                    val title = tx.merchant.ifBlank { tx.description }.ifBlank { if (isBangla) "অন্যান্য" else "Entry" }
                    val txDate = dateFmt.format(Date(tx.txTimestampMillis))
                    val isIncome = tx.txType == "INCOME" || tx.txType == "REFUND"
                    val amtPaint = if (isIncome) {
                        newTextPaint(10f, "#059669", bold = true)
                    } else {
                        newTextPaint(10f, "#DC2626", bold = true)
                    }
                    val prefix = if (isIncome) "+" else "−"
                    drawWrappedText(
                        "$txDate  •  $title",
                        MARGIN_PT,
                        y + 1f,
                        contentWidth * 0.66f,
                        rowNamePaint,
                    )
                    drawWrappedText(
                        "$prefix${fmt(tx.reportingAmountMinor)}",
                        MARGIN_PT + contentWidth * 0.68f,
                        y + 1f,
                        contentWidth * 0.32f,
                        amtPaint,
                        alignment = Layout.Alignment.ALIGN_OPPOSITE,
                    )
                    y += 20f
                    canvas.drawLine(MARGIN_PT, y, MARGIN_PT + contentWidth, y, strokePaint)
                    y += 5f
                }
            }

            // Footer
            val footerPaint = newTextPaint(9f, "#94A3B8", bold = false)
            val generatedAt = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(Date())
            drawWrappedText(
                "$appBrandName • Generated $generatedAt",
                MARGIN_PT,
                PAGE_HEIGHT_PT - 28f,
                contentWidth,
                footerPaint,
                alignment = Layout.Alignment.ALIGN_CENTER,
            )

            document.finishPage(page)
            FileOutputStream(outputFile).use { out ->
                document.writeTo(out)
            }
            outputFile
        } finally {
            document.close()
        }
    }

    fun buildShareIntent(context: Context, pdfFile: File, title: String): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, pdfFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
