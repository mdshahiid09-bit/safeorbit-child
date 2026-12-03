package com.safeorbit.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.safeorbit.android.R
import kotlinx.coroutines.delay

@Composable
fun SafeOrbitSplashWrapper(content: @Composable () -> Unit) {
    var showSplash by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(1600L)
        showSplash = false
    }
    if (showSplash) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF060B1A)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.app_logo),
                    contentDescription = "SafeOrbit Logo",
                    modifier = Modifier
                        .size(160.dp)
                        .clip(RoundedCornerShape(36.dp))
                )
                Text(
                    text = "SafeOrbit",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Real-Time Child Protection",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF7AD0FF)
                )
                Spacer(modifier = Modifier.height(8.dp))
                CircularProgressIndicator(
                    color = Color(0xFF7AD0FF),
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    } else {
        content()
    }
}
