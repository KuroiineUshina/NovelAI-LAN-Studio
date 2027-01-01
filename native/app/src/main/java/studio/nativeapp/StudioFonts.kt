package studio.nativeapp

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily

val studioFonts=linkedMapOf(
    "시스템 기본" to 0,
    "Noto Sans KR" to R.font.notosanskr,
    "나눔고딕" to R.font.nanumgothic,
    "고운돋움" to R.font.gowundodum,
    "IBM Plex Sans KR" to R.font.ibmplexsanskr,
    "Noto Serif KR" to R.font.notoserifkr,
    "나눔명조" to R.font.nanummyeongjo,
    "고운바탕" to R.font.gowunbatang,
    "함렛" to R.font.hahmlet)

@Composable fun studioTypography(name:String):Typography=remember(name){
    val type=Typography()
    val id=studioFonts[name]?:0
    if(id==0)type else{
        val family=FontFamily(Font(id))
        type.copy(
            displayLarge=type.displayLarge.copy(fontFamily=family),
            displayMedium=type.displayMedium.copy(fontFamily=family),
            displaySmall=type.displaySmall.copy(fontFamily=family),
            headlineLarge=type.headlineLarge.copy(fontFamily=family),
            headlineMedium=type.headlineMedium.copy(fontFamily=family),
            headlineSmall=type.headlineSmall.copy(fontFamily=family),
            titleLarge=type.titleLarge.copy(fontFamily=family),
            titleMedium=type.titleMedium.copy(fontFamily=family),
            titleSmall=type.titleSmall.copy(fontFamily=family),
            bodyLarge=type.bodyLarge.copy(fontFamily=family),
            bodyMedium=type.bodyMedium.copy(fontFamily=family),
            bodySmall=type.bodySmall.copy(fontFamily=family),
            labelLarge=type.labelLarge.copy(fontFamily=family),
            labelMedium=type.labelMedium.copy(fontFamily=family),
            labelSmall=type.labelSmall.copy(fontFamily=family)
        )
    }
}
