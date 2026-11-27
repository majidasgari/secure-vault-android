package ir.maxv.securevault.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.maxv.securevault.core.CredentialFields

/**
 * A Shetab card, drawn from the entry's own fields.
 *
 * The card is a *preview*, not a reproduction of the bank's artwork: the brand colour and the
 * name only (no logo files ship with the app). The palette is the same curated list the desktop
 * viewer uses, so a card looks the same on both clients.
 */
private data class BankStyle(val needles: List<String>, val color: String, val label: String)

private val BANK_STYLES = listOf(
    BankStyle(listOf("ملی", "melli"), "#b3122f", "بانک ملی ایران"),
    BankStyle(listOf("ملت", "mellat"), "#d21f2c", "بانک ملت"),
    BankStyle(listOf("صادرات", "saderat"), "#0b4f8a", "بانک صادرات ایران"),
    BankStyle(listOf("تجارت", "tejarat"), "#0a63a8", "بانک تجارت"),
    BankStyle(listOf("پارسیان", "parsian"), "#0f4c81", "بانک پارسیان"),
    BankStyle(listOf("پاسارگاد", "pasargad"), "#a8873b", "بانک پاسارگاد"),
    BankStyle(listOf("سامان", "saman"), "#0099d8", "بانک سامان"),
    BankStyle(listOf("کشاورزی", "keshavarzi"), "#2f7d3a", "بانک کشاورزی"),
    BankStyle(listOf("رفاه", "refah"), "#1d6fb8", "بانک رفاه کارگران"),
    BankStyle(listOf("سپه", "sepah"), "#153f77", "بانک سپه"),
    BankStyle(listOf("مسکن", "maskan"), "#13795b", "بانک مسکن"),
    BankStyle(listOf("آینده", "ayandeh"), "#5b3a8e", "بانک آینده"),
    BankStyle(listOf("شهر", "shahr"), "#0b6e8f", "بانک شهر"),
    BankStyle(listOf("اقتصاد نوین", "en bank"), "#b08d2e", "بانک اقتصاد نوین"),
    BankStyle(listOf("سینا", "sina"), "#0b5f9e", "بانک سینا"),
    BankStyle(listOf("گردشگری", "gardeshgari"), "#00796b", "بانک گردشگری"),
    BankStyle(listOf("دی", "dey"), "#a3272d", "بانک دی"),
    BankStyle(listOf("بلوبانک", "blubank", "blue"), "#0057ff", "بلوبانک"),
    BankStyle(listOf("خاورمیانه", "middle east"), "#0a3d62", "بانک خاورمیانه"),
    BankStyle(listOf("مهر ایران", "mehr"), "#0a7a44", "بانک قرض‌الحسنه مهر ایران"),
    BankStyle(listOf("ایران زمین", "zamin"), "#2e7d32", "بانک ایران زمین"),
)

/** Return ``(colour, display name)`` for a card's bank (substring match, Persian or Latin). */
fun bankStyle(name: String): Pair<String, String> {
    val text = name.trim()
    val lowered = text.lowercase()
    for (style in BANK_STYLES) {
        if (style.needles.any { lowered.contains(it.lowercase()) }) return style.color to style.label
    }
    return "#2b3a55" to text.ifEmpty { "کارت بانکی" }
}

/** Group a card number in fours, hiding the middle groups (first four and last four stay). */
fun maskCardNumber(number: String): String {
    val digits = number.filter { it.isDigit() }
    if (digits.isEmpty()) return ""
    val groups = digits.chunked(4).toMutableList()
    if (groups.size >= 3) {
        return (listOf(groups.first()) + List(groups.size - 2) { "••••" } + listOf(groups.last()))
            .joinToString(" ")
    }
    return groups.joinToString(" ")
}

@Composable
fun BankCardView(fields: CredentialFields, modifier: Modifier = Modifier) {
    val (color, label) = bankStyle(fields.bank)
    val base = runCatching { Color(android.graphics.Color.parseColor(color)) }.getOrDefault(Color(0xFF2B3A55))
    Box(
        modifier
            .fillMaxWidth()
            .height(190.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(base.copy(alpha = 1f), base.copy(alpha = 0.72f)),
                )
            )
            .padding(16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                maskCardNumber(fields.number).ifEmpty { "•••• •••• •••• ••••" },
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                letterSpacing = 1.sp,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(
                    fields.expiry,
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    fields.holder,
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
