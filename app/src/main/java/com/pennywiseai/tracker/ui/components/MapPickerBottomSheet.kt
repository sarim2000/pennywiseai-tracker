package com.pennywiseai.tracker.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import java.util.Locale

private class MapWebBridge(private val onCoordsPicked: (Double, Double) -> Unit) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onLocationSelected(lat: Double, lng: Double) {
        mainHandler.post {
            onCoordsPicked(lat, lng)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapPickerBottomSheet(
    initialLatitude: Double? = null,
    initialLongitude: Double? = null,
    onLocationPicked: (Double, Double) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hasLocationPermission = remember(context) {
        androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED || androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    val deviceLocation = remember(hasLocationPermission) {
        if ((initialLatitude == null || initialLongitude == null) && hasLocationPermission) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            try {
                val providers = lm?.getProviders(true) ?: emptyList()
                var best: android.location.Location? = null
                for (p in providers) {
                    val loc = try { lm?.getLastKnownLocation(p) } catch (_: SecurityException) { null } ?: continue
                    if (best == null || loc.time > best.time) best = loc
                }
                best?.let { it.latitude to it.longitude }
            } catch (_: Exception) {
                null
            }
        } else null
    }

    val defaultLat = initialLatitude ?: deviceLocation?.first ?: 20.5937
    val defaultLng = initialLongitude ?: deviceLocation?.second ?: 78.9629
    val hasInitial = initialLatitude != null || (hasLocationPermission && deviceLocation != null)

    var currentLat by remember { mutableDoubleStateOf(defaultLat) }
    var currentLng by remember { mutableDoubleStateOf(defaultLng) }

    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    LaunchedEffect(Unit) { sheetState.expand() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Icon(
                        imageVector = Icons.Default.Place,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.txn_detail_location_pick_on_map),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = null)
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                OsmMapView(
                    initLat = defaultLat,
                    initLng = defaultLng,
                    zoom = if (hasInitial) 15 else 5,
                    onLocationSelected = { lat, lng ->
                        currentLat = lat
                        currentLng = lng
                    }
                )
            }

            Text(
                text = "%.5f, %.5f".format(Locale.US, currentLat, currentLng),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.add_cancel))
                }
                Button(
                    onClick = {
                        onLocationPicked(currentLat, currentLng)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.add_save))
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OsmMapView(
    initLat: Double,
    initLng: Double,
    zoom: Int,
    onLocationSelected: (Double, Double) -> Unit
) {
    var isMapLoading by remember { mutableStateOf(true) }
    val htmlContent = remember(initLat, initLng, zoom) {
        """
        <!DOCTYPE html>
        <html>
        <head>
        <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
        <link rel="stylesheet" href="https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css" />
        <script src="https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js"></script>
        <style>
          html, body, #map { width: 100%; height: 100%; margin: 0; padding: 0; background: #e5e3df; }
          .leaflet-control-attribution { font-size: 8px; background: rgba(255,255,255,0.7); }
        </style>
        </head>
        <body>
        <div id="map"></div>
        <script>
          function initMap() {
            if (typeof L === 'undefined') {
              setTimeout(initMap, 50);
              return;
            }
            try {
              var initLat = $initLat;
              var initLng = $initLng;
              var map = L.map('map', {
                    zoomControl: false,
                    attributionControl: true,
                    dragging: true,
                    touchZoom: true
                }).setView([initLat, initLng], $zoom);
              
              L.control.zoom({ position: 'topright' }).addTo(map);
              
              L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
                  maxZoom: 19,
                  attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
                  referrerPolicy: 'origin'
              }).addTo(map);

              var marker = L.marker([initLat, initLng], { draggable: true }).addTo(map);

              function updateCoords(lat, lng) {
                  if (window.AndroidBridge && window.AndroidBridge.onLocationSelected) {
                      window.AndroidBridge.onLocationSelected(lat, lng);
                  }
              }

              marker.on('dragend', function(e) {
                  var latlng = e.target.getLatLng();
                  updateCoords(latlng.lat, latlng.lng);
              });

              map.on('click', function(e) {
                  marker.setLatLng(e.latlng);
                  updateCoords(e.latlng.lat, e.latlng.lng);
              });

              updateCoords(initLat, initLng);

              var mapEl = document.getElementById('map');
              if (typeof ResizeObserver !== 'undefined') {
                  new ResizeObserver(function() {
                      map.invalidateSize();
                  }).observe(mapEl);
              }
              setTimeout(function() {
                  map.invalidateSize();
              }, 350);
            } catch (err) {
              console.error("Map error: " + err);
            }
          }

          if (document.readyState === 'complete' || document.readyState === 'interactive') {
            initMap();
          } else {
            window.addEventListener('load', initMap);
          }
        </script>
        </body>
        </html>
        """.trimIndent()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    @Suppress("DEPRECATION")
                    settings.apply {
                        javaScriptEnabled = true
                        userAgentString = "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}/1.0 (+https://github.com/paresh996; contact: paresh996@gmail.com)"
                        cacheMode = WebSettings.LOAD_DEFAULT
                        domStorageEnabled = true
                        databaseEnabled = true
                        setSupportZoom(true)
                        builtInZoomControls = true
                        displayZoomControls = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        allowFileAccess = true
                        allowContentAccess = true
                    }
                    setOnTouchListener { v, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN,
                            MotionEvent.ACTION_POINTER_DOWN,
                            MotionEvent.ACTION_MOVE -> {
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            MotionEvent.ACTION_UP,
                            MotionEvent.ACTION_CANCEL -> {
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                            }
                        }
                        false
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            Log.d("MapPickerWebView", "${consoleMessage?.message()} [line ${consoleMessage?.lineNumber()}]")
                            return true
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            isMapLoading = false
                        }
                    }
                    addJavascriptInterface(MapWebBridge(onLocationSelected), "AndroidBridge")
                    loadDataWithBaseURL(
                        "https://com.pennywiseai.tracker/",
                        htmlContent,
                        "text/html",
                        "UTF-8",
                        null
                    )
                }
            },
            update = { /* No-op: avoid reloading HTML page on Compose state recompositions */ },
            modifier = Modifier.fillMaxSize()
        )

        if (isMapLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(Dimensions.Icon.medium),
                    strokeWidth = 3.dp
                )
            }
        }
    }
}
