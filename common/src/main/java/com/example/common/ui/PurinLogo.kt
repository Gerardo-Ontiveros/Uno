package com.example.common.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

const val GAME_NAME = "Uno Purin"

/**
 * Logo vertical: Purin arriba y, debajo, "UNO" en un óvalo rojo (como en las cartas de Sanrio)
 * con "PURIN" en letras separadas. [size] es el tamaño del personaje; el texto escala con él.
 */
@Composable
fun UnoPurinLogo(size: Dp, modifier: Modifier = Modifier) {
    val unoSp = (size.value * 0.46f).sp
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PurinCharacter(size = size)
        Spacer(Modifier.height(size * 0.04f))
        UnoBadge(fontSize = unoSp)
        Spacer(Modifier.height(size * 0.05f))
        PurinText(
            text = "P U R I N",
            size = (size.value * 0.16f).sp,
            weight = FontWeight.Black,
            color = PurinColors.Caramel
        )
    }
}

/** Logo horizontal compacto para encabezados: personaje + "Uno Purin". */
@Composable
fun UnoPurinWordmark(height: Dp, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(height * 0.25f)
    ) {
        PurinCharacter(size = height)
        PurinText(
            text = GAME_NAME,
            size = (height.value * 0.7f).sp,
            weight = FontWeight.Black,
            color = PurinColors.Brown
        )
    }
}

/** El óvalo rojo con "UNO" amarillo. */
@Composable
fun UnoBadge(fontSize: androidx.compose.ui.unit.TextUnit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .shadow(6.dp, shape)
            .background(PurinColors.Red, shape)
            .border(3.dp, Color.White, shape)
            .padding(horizontal = (fontSize.value * 0.45f).dp, vertical = (fontSize.value * 0.02f).dp),
        contentAlignment = Alignment.Center
    ) {
        PurinText(
            text = "UNO",
            size = fontSize,
            weight = FontWeight.Black,
            color = PurinColors.Gold
        )
    }
}
