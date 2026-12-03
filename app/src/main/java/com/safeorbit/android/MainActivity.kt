package com.safeorbit.android

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import com.safeorbit.android.service.GuardWatchdogWorker
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.safeorbit.android.service.ChildGuardService
import com.safeorbit.android.ui.screens.*
import com.safeorbit.android.ui.theme.SafeOrbitTheme
import com.safeorbit.android.update.GitHubAppUpdater
import com.safeorbit.android.update.ReleaseUpdateInfo
import com.safeorbit.android.viewmodel.ChildViewModel
import rikka.shizuku.Shizuku

class MainActivity : FragmentActivity() {

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            // Granted
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GuardWatchdogWorker.schedule(this)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }

        try {
            val serviceIntent = Intent(this, ChildGuardService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
        } catch (_: Throwable) {
        }

        setContent {
            com.safeorbit.android.ui.SafeOrbitSplashWrapper {
            SafeOrbitTheme {
                SafeOrbitAppRoot()
            }
        
            }
        }
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafeOrbitAppRoot(vm: ChildViewModel = viewModel()) {
    val context = LocalContext.current
    val maintenance by vm.maintenanceState.collectAsState()
    val currentUser by vm.currentUser.collectAsState()
    val banner by vm.statusMessage.collectAsState()

    var unlocked by remember { mutableStateOf(!vm.prefs.hasPinSet()) }
    var authLoading by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }

    var forcedUpdate by remember { mutableStateOf<ReleaseUpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        forcedUpdate = GitHubAppUpdater.checkForUpdate(context)
    }

    forcedUpdate?.let { update ->
        ForceUpdateScreen(updateInfo = update)
        return
    }

    if (maintenance.enabled) {
        FullScreenMaintenanceOverlay(maintenance)
        return
    }

    if (!unlocked && vm.prefs.hasPinSet()) {
        BiometricPinLockScreen(
            prefs = vm.prefs,
            onUnlocked = { unlocked = true }
        )
        return
    }

    val webClientId = remember {
        val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (id != 0) context.getString(id) else ""
    }

    val googleClient = remember(webClientId) {
        val builder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).requestEmail()
        if (webClientId.isNotBlank()) builder.requestIdToken(webClientId)
        GoogleSignIn.getClient(context, builder.build())
    }

    val signInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(res.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val idToken = account.idToken
            if (idToken != null) {
                FirebaseAuth.getInstance().signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))
                    .addOnCompleteListener { authTask ->
                        authLoading = false
                        if (!authTask.isSuccessful) {
                            authError = authTask.exception?.localizedMessage ?: "Authentication failed"
                        }
                    }
            } else {
                authLoading = false
                authError = "Missing ID Token. Add signed APK SHA-1 in Firebase Console."
            }
        } catch (e: ApiException) {
            authLoading = false
            authError = "Google Sign-In Error (${e.statusCode}). Add SHA-1 fingerprint to Firebase."
        }
    }

    if (currentUser == null) {
        ChildLoginScreen(
            isLoading = authLoading,
            errorMessage = authError,
            onGoogleSignInClick = {
                authLoading = true
                authError = null
                signInLauncher.launch(googleClient.signInIntent)
            }
        )
        return
    }

    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "home"
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearStatusMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SafeOrbit Shield") }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = route == "home",
                    onClick = { navController.navigate("home") { launchSingleTop = true } },
                    icon = { Icon(Icons.Rounded.QrCode2, contentDescription = null) },
                    label = { Text("Pairing") }
                )
                NavigationBarItem(
                    selected = route == "permissions",
                    onClick = { navController.navigate("permissions") { launchSingleTop = true } },
                    icon = { Icon(Icons.Rounded.Bolt, contentDescription = null) },
                    label = { Text("Shizuku") }
                )
                NavigationBarItem(
                    selected = route == "wellbeing",
                    onClick = { navController.navigate("wellbeing") { launchSingleTop = true } },
                    icon = { Icon(Icons.Rounded.BarChart, contentDescription = null) },
                    label = { Text("Wellbeing") }
                )
                NavigationBarItem(
                    selected = route == "security",
                    onClick = { navController.navigate("security") { launchSingleTop = true } },
                    icon = { Icon(Icons.Rounded.Fingerprint, contentDescription = null) },
                    label = { Text("Security") }
                )
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(padding)
        ) {
            composable("home") { ChildHomePairingScreen(vm) }
            composable("permissions") { ChildPermissionsScreen(vm) }
            composable("wellbeing") { ChildWellbeingScreen(vm) }
            composable("security") { ChildSecurityScreen(vm) }
            }
        }
    }
