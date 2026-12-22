/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.idea.streaming.emulator

import com.android.SdkConstants.PRIMARY_DISPLAY_ID
import com.android.annotations.concurrency.UiThread
import com.android.emulation.control.incubating.ActiveCalls
import com.android.emulation.control.incubating.AnimationState
import com.android.emulation.control.incubating.Call
import com.android.emulation.control.incubating.CarEvent
import com.android.emulation.control.incubating.CarServiceGrpc
import com.android.emulation.control.incubating.CellInfo
import com.android.emulation.control.incubating.GetAllVehiclePropertiesRequest
import com.android.emulation.control.incubating.GetAllVehiclePropertiesResponse
import com.android.emulation.control.incubating.GetVehiclePropertyMetadataRequest
import com.android.emulation.control.incubating.GetVehiclePropertyMetadataResponse
import com.android.emulation.control.incubating.GetVehiclePropertyRequest
import com.android.emulation.control.incubating.ListVehiclePropertyConfigsRequest
import com.android.emulation.control.incubating.ListVehiclePropertyConfigsResponse
import com.android.emulation.control.incubating.ModemGrpc
import com.android.emulation.control.incubating.PhoneEvent
import com.android.emulation.control.incubating.Poster
import com.android.emulation.control.incubating.PosterList
import com.android.emulation.control.incubating.ReloadEnvironmentRequest
import com.android.emulation.control.incubating.ReloadEnvironmentResponse
import com.android.emulation.control.incubating.SetVehiclePropertiesRequest
import com.android.emulation.control.incubating.SetVehiclePropertiesResponse
import com.android.emulation.control.incubating.SmsMessage as ModemSmsMessage
import com.android.emulation.control.incubating.VehicleEvent
import com.android.emulation.control.incubating.VehiclePropConfig as VehicleServicePropConfig
import com.android.emulation.control.incubating.VehiclePropValue as VehicleServicePropValue
import com.android.emulation.control.incubating.VehicleServiceGrpc
import com.android.emulation.control.incubating.VirtualSceneServiceGrpc
import com.android.emulation.control.incubating.vhal.MsgType
import com.android.emulation.control.incubating.vhal.Status as VhalStatus
import com.android.emulation.control.incubating.vhal.VehicleHalMessage
import com.android.emulation.control.incubating.vhal.VehiclePropConfig
import com.android.emulation.control.incubating.vhal.VehiclePropStatus
import com.android.emulation.control.incubating.vhal.VehiclePropValue
import com.android.emulator.control.AnimationState as SceneAnimationState
import com.android.emulator.control.AnimationStateTarget
import com.android.emulator.control.BatteryState
import com.android.emulator.control.CameraList
import com.android.emulator.control.CameraNotification
import com.android.emulator.control.ClipData
import com.android.emulator.control.DisplayConfiguration
import com.android.emulator.control.DisplayConfigurations
import com.android.emulator.control.DisplayConfigurationsChangedNotification
import com.android.emulator.control.DisplayMode as DisplayModeMessage
import com.android.emulator.control.DisplayPowerModeNotification
import com.android.emulator.control.EmulatorControllerGrpc
import com.android.emulator.control.EmulatorStatus
import com.android.emulator.control.Environment
import com.android.emulator.control.ExtendedControlsStatus
import com.android.emulator.control.Fingerprint
import com.android.emulator.control.FoldedDisplay
import com.android.emulator.control.GpsState
import com.android.emulator.control.Image
import com.android.emulator.control.ImageFormat
import com.android.emulator.control.ImageFormat.ImgFormat
import com.android.emulator.control.InputEvent
import com.android.emulator.control.KeyboardEvent
import com.android.emulator.control.LedIndicator
import com.android.emulator.control.MicrophoneState
import com.android.emulator.control.MouseEvent
import com.android.emulator.control.Notification
import com.android.emulator.control.PaneEntry
import com.android.emulator.control.ParameterValue
import com.android.emulator.control.PhoneResponse
import com.android.emulator.control.PhysicalModelValue
import com.android.emulator.control.PhysicalModelValue.PhysicalType
import com.android.emulator.control.Posture
import com.android.emulator.control.Posture.PostureValue
import com.android.emulator.control.Rotation
import com.android.emulator.control.Rotation.SkinRotation
import com.android.emulator.control.RotationRadian
import com.android.emulator.control.SensorValue
import com.android.emulator.control.SensorValue.SensorType
import com.android.emulator.control.SetAnimationStateRequest
import com.android.emulator.control.SmsMessage
import com.android.emulator.control.SnapshotDetails
import com.android.emulator.control.SnapshotFilter
import com.android.emulator.control.SnapshotList
import com.android.emulator.control.SnapshotPackage
import com.android.emulator.control.SnapshotServiceGrpc
import com.android.emulator.control.ThemingStyle
import com.android.emulator.control.TouchEvent
import com.android.emulator.control.UiControllerGrpc
import com.android.emulator.control.Velocity
import com.android.emulator.control.VmRunState
import com.android.emulator.control.XrOptions
import com.android.emulator.snapshot.SnapshotOuterClass.Image as SnapshotImage
import com.android.emulator.snapshot.SnapshotOuterClass.Snapshot
import com.android.io.readImage
import com.android.io.writeImage
import com.android.sdklib.AndroidVersion
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.LocalEmulatorProvisionerPlugin
import com.android.sdklib.deviceprovisioner.PairedGlassesInfo
import com.android.sdklib.deviceprovisioner.RunningAvd.RunType
import com.android.sdklib.devices.DeviceManager
import com.android.sdklib.devices.DeviceManager.DeviceCategory
import com.android.sdklib.devices.DeviceResourceTable
import com.android.sdklib.internal.avd.BootMode
import com.android.sdklib.internal.avd.BootSnapshot
import com.android.sdklib.internal.avd.ColdBoot
import com.android.sdklib.internal.avd.ConfigKey
import com.android.sdklib.internal.avd.HardwareProperties
import com.android.sdklib.internal.avd.QuickBoot
import com.android.sdklib.repository.targets.SystemImageManager
import com.android.sdklib.util.ProcessHandleProvider
import com.android.testutils.FakeProcessHandle
import com.android.testutils.TestUtils
import com.android.tools.adtui.ImageUtils.ALPHA_MASK
import com.android.tools.adtui.ImageUtils.getCroppedImage
import com.android.tools.adtui.ImageUtils.rotateByQuadrants
import com.android.tools.adtui.ImageUtils.rotateByQuadrantsAndScale
import com.android.tools.adtui.ImageUtils.scale
import com.android.tools.adtui.util.normalizedRotation
import com.android.tools.adtui.util.scaled
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.io.grpc.ForwardingServerCall.SimpleForwardingServerCall
import com.android.tools.idea.io.grpc.ForwardingServerCallListener.SimpleForwardingServerCallListener
import com.android.tools.idea.io.grpc.Metadata
import com.android.tools.idea.io.grpc.MethodDescriptor
import com.android.tools.idea.io.grpc.Server
import com.android.tools.idea.io.grpc.ServerCall
import com.android.tools.idea.io.grpc.ServerCallHandler
import com.android.tools.idea.io.grpc.ServerInterceptor
import com.android.tools.idea.io.grpc.ServerInterceptors
import com.android.tools.idea.io.grpc.ServerMethodDefinition
import com.android.tools.idea.io.grpc.ServerServiceDefinition
import com.android.tools.idea.io.grpc.Status
import com.android.tools.idea.io.grpc.StatusRuntimeException
import com.android.tools.idea.io.grpc.inprocess.InProcessServerBuilder
import com.android.tools.idea.io.grpc.stub.ServerCallStreamObserver
import com.android.tools.idea.io.grpc.stub.StreamObserver
import com.android.tools.idea.protobuf.ByteString
import com.android.tools.idea.protobuf.BytesValue
import com.android.tools.idea.protobuf.CodedOutputStream
import com.android.tools.idea.protobuf.Empty
import com.android.tools.idea.protobuf.MessageOrBuilder
import com.android.tools.idea.protobuf.TextFormat.shortDebugString
import com.android.tools.idea.streaming.core.interpolate
import com.android.tools.idea.streaming.emulator.EmulatorConfiguration.PostureDescriptor
import com.android.tools.idea.streaming.emulator.actions.isVideo
import com.android.utils.FileUtils.copyDirectory
import com.android.utils.NullLogger
import com.android.utils.readKeyValueFile
import com.android.utils.updateKeyValueFile
import com.android.utils.writeKeyValueFile
import com.google.common.base.Predicates.alwaysTrue
import com.google.common.util.concurrent.SettableFuture
import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.util.text.StringUtil.parseInt
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.io.createDirectories
import com.intellij.util.ui.UIUtil
import icons.StudioIcons
import java.awt.Color
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.RenderingHints.KEY_ANTIALIASING
import java.awt.RenderingHints.KEY_RENDERING
import java.awt.RenderingHints.VALUE_ANTIALIAS_ON
import java.awt.RenderingHints.VALUE_RENDER_QUALITY
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.awt.image.BufferedImage.TYPE_INT_ARGB
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Predicate
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.invoke
import org.junit.Assert.fail

/** Fake emulator for use in tests. Provides in-process gRPC services. */
class FakeEmulator(val avdFolder: Path, val grpcPort: Int, val registrationDirectory: Path) {

  private var pid: Long = grpcPort.toLong()
  private val registrationFile: Path
    get() = registrationDirectory.resolve("pid_$pid.ini")

  private val executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("FakeEmulatorControllerService", 1)
  private val coroutineDispatcher = executor.asCoroutineDispatcher()
  private var grpcServer: Server? = null
  private val lifeCycleLock = Any()
  private var startTime = 0L

  private val config = EmulatorConfiguration.readAvdDefinition(avdFolder)
  private val foldedDisplayRegion: FoldedDisplay? = readDisplayRegion(avdFolder)

  val isRunning: Boolean
    get() {
      return synchronized(lifeCycleLock) { startTime != 0L }
    }

  @Volatile var displayRotation: SkinRotation = SkinRotation.PORTRAIT
  private var screenshotStreamRequest: ImageFormat? = null
  @Volatile private var screenshotStreamObserver: StreamObserver<Image>? = null
  @Volatile private var clipboardStreamObserver: StreamObserver<ClipData>? = null
  @Volatile private var notificationStreamObserver: StreamObserver<Notification>? = null
  @Volatile private var animationStateStreamObserver: StreamObserver<SceneAnimationState>? = null
  @Volatile private var phoneEventStreamObserver: StreamObserver<PhoneEvent>? = null
  @Volatile private var carEventStreamObserver: StreamObserver<CarEvent>? = null
  @Volatile private var pendingCarEventStreamObserver: StreamObserver<CarEvent>? = null
  private val nextRawCarEventFrame = AtomicReference<ByteArray?>()
  @Volatile var carEventStreamEnabled: Boolean = true
  @Volatile var deferCarEventStreamRegistration: Boolean = false
  @Volatile var carEventMessageHandler: ((VehicleHalMessage) -> Boolean)? = null
  @Volatile private var vehicleEventStreamObserver: StreamObserver<VehicleEvent>? = null
  /** Host-side VHAL metadata returned by `VehicleService.getVehiclePropertyMetadata`. */
  @Volatile var vehiclePropertyMetadata: GetVehiclePropertyMetadataResponse = GetVehiclePropertyMetadataResponse.getDefaultInstance()
  @Volatile var classicQemu: Boolean = false
  val hasPhoneEventStream: Boolean
    get() = phoneEventStreamObserver != null

  val hasCarEventStream: Boolean
    get() = carEventStreamObserver != null

  val hasVehicleEventStream: Boolean
    get() = vehicleEventStreamObserver != null

  private val vehicleProperties =
    ConcurrentHashMap<Pair<Int, Int>, VehiclePropValue>().apply {
      if (config.deviceType == DeviceType.AUTOMOTIVE) {
        putAll(createDefaultVehicleProperties())
      }
    }
  private val overriddenSensors = ConcurrentHashMap<SensorType, List<Float>>()
  @Volatile
  var displays =
    listOf(DisplayConfiguration.newBuilder().setWidth(config.displayWidth).setHeight(config.displayHeight).setDpi(config.density).build())
    private set

  @Volatile
  var batteryStatus: BatteryState = BatteryState.newBuilder().setChargeLevel(100).setStatus(BatteryState.BatteryStatus.NOT_CHARGING).build()
  @Volatile var gpsLocation: GpsState = GpsState.newBuilder().setSignalEnabled(true).build()
  @Volatile var cellInfo: CellInfo = CellInfo.getDefaultInstance()
  @Volatile
  var activeCalls: List<Call> = emptyList()
    private set

  @Volatile var receivedSms: List<ModemSmsMessage> = emptyList()
  @Volatile var fingerprint: Fingerprint = Fingerprint.getDefaultInstance()
  @Volatile
  var posters: Map<String, Poster> =
    mapOf(
      "wall" to Poster.newBuilder().setName("wall").setMinWidth(0.2f).setMaxWidth(2.0f).setScale(1.0f).build(),
      "table" to Poster.newBuilder().setName("table").setMinWidth(0.2f).setMaxWidth(1.0f).setScale(1.0f).build(),
    )
  @Volatile var animationState: AnimationState = AnimationState.newBuilder().setTvOn(true).build()
  @Volatile
  var environmentAnimationState: SceneAnimationState =
    SceneAnimationState.newBuilder().setState(SceneAnimationState.State.STATE_UNKNOWN).build()
    private set

  fun updateEnvironmentAnimationState(state: SceneAnimationState) {
    executor.execute {
      environmentAnimationState = state
      animationStateStreamObserver?.sendStreamingResponse(state)
    }
  }

  /** Completes the current animation state stream, if any. */
  fun endEnvironmentAnimationStateStream() {
    executor.execute {
      animationStateStreamObserver?.onCompleted()
      animationStateStreamObserver = null
    }
  }

  @Volatile var deviceRotation: List<Float> = listOf(0f, 0f, 0f)
  @Volatile var devicePosition: List<Float> = listOf(0f, 0f, 0f)
  @Volatile var ambientTemperature: Float = 0f
  @Volatile var magneticField: List<Float> = listOf(0f, 5.9f, -48.4f)
  @Volatile var proximity: Float = 1f
  @Volatile var light: Float = 0f
  @Volatile var pressure: Float = 0f
  @Volatile var humidity: Float = 0f
  @Volatile var heartRate: Float = 0f
  @Volatile
  var hingeAngles: List<Float> =
    listOf(config.postures.lastOrNull { it.valueType == PostureDescriptor.ValueType.HINGE_ANGLE }?.maxValue?.toFloat() ?: 180f)
  @Volatile
  var rollablePercentages: List<Float> =
    listOf(config.postures.lastOrNull { it.valueType == PostureDescriptor.ValueType.ROLL_PERCENTAGE }?.maxValue?.toFloat() ?: 100f)

  @Volatile
  var devicePosture: PostureValue? = config.postures.lastOrNull()?.posture
    private set(value) {
      if (value != null && value != field) {
        field = value
        foldedDisplay = if (value == PostureValue.POSTURE_CLOSED) foldedDisplayRegion else null
        executor.execute { notificationStreamObserver?.sendStreamingResponse(createPostureNotification(value)) }
      }
    }

  @Volatile
  var xrOptions: XrOptions = XrOptions.newBuilder().setEnvironment(XrOptions.Environment.LIVING_ROOM_DAY).build()
    private set(value) {
      if (value != field) {
        field = value
        executor.execute { notificationStreamObserver?.sendStreamingResponse(Notification.newBuilder().setXrOptions(value).build()) }
      }
    }

  @Volatile
  var microphoneState: MicrophoneState = MicrophoneState.newBuilder().build()
    set(value) {
      if (value != field) {
        field = value
        executor.execute { notificationStreamObserver?.sendStreamingResponse(Notification.newBuilder().setMicrophoneState(value).build()) }
      }
    }

  @Volatile
  var ledStates: Map<LedIndicator.Facing, LedIndicator> = emptyMap()
    private set

  fun setLedState(facing: LedIndicator.Facing, color: Color?) {
    val state = if (color != null) LedIndicator.State.ON else LedIndicator.State.OFF
    val ledBuilder = LedIndicator.newBuilder().setId(facing.number + 1).setFacing(facing).setState(state)
    if (color != null) {
      ledBuilder.color = color.rgb
    }
    val led = ledBuilder.build()
    ledStates = ledStates + (facing to led)
    executor.execute { notificationStreamObserver?.sendStreamingResponse(Notification.newBuilder().setLedIndicator(led).build()) }
  }

  var displayPowerModes: Map<Int, DisplayPowerModeNotification> = emptyMap()
    private set

  fun setDisplayPowerMode(displayId: Int, powerMode: DisplayPowerModeNotification.PowerMode) {
    val notification = DisplayPowerModeNotification.newBuilder().setDisplay(displayId).setPowerMode(powerMode).build()
    displayPowerModes = displayPowerModes + (displayId to notification)
    executor.execute {
      notificationStreamObserver?.sendStreamingResponse(Notification.newBuilder().setDisplayPowerMode(notification).build())
      val screenshotObserver = screenshotStreamObserver
      val request = screenshotStreamRequest
      if (screenshotObserver != null && request != null) {
        sendScreenshot(request, screenshotObserver)
      }
    }
  }

  fun isDisplayOff(displayId: Int = PRIMARY_DISPLAY_ID): Boolean =
    displayPowerModes[displayId]?.powerMode == DisplayPowerModeNotification.PowerMode.OFF

  private var foldedDisplay: FoldedDisplay? = null
    set(value) {
      if (field != value) {
        field = value
        val screenshotObserver = screenshotStreamObserver ?: return
        val request = screenshotStreamRequest ?: return
        sendScreenshot(request, screenshotObserver)
      }
    }

  private val clipboardInternal = AtomicReference("")
  var clipboard: String
    get() = clipboardInternal.get()
    set(value) {
      val oldValue = clipboardInternal.getAndSet(value)
      if (value != oldValue) {
        executor.execute { clipboardStreamObserver?.sendStreamingResponse(ClipData.newBuilder().setText(value).build()) }
      }
    }

  private var virtualSceneCameraActiveInternal = AtomicBoolean()
  var virtualSceneCameraActive: Boolean
    get() = virtualSceneCameraActiveInternal.get()
    set(value) {
      val oldValue = virtualSceneCameraActiveInternal.getAndSet(value)
      if (value != oldValue) {
        executor.execute {
          notificationStreamObserver?.sendStreamingResponse(createVirtualSceneCameraNotification(value, PRIMARY_DISPLAY_ID))
        }
      }
    }

  var displayMode = config.displayModes.firstOrNull { it.width == config.displayWidth && it.height == config.displayHeight }
  var hostCameras: CameraList = CameraList.getDefaultInstance()
  val avdName: String
    get() = config.avdName

  val deviceType: DeviceType
    get() = config.deviceType

  val deviceId: DeviceId = DeviceId(LocalEmulatorProvisionerPlugin.PLUGIN_ID, false, "path=$avdFolder")
  val deviceHandle: FakeDeviceHandle = FakeDeviceHandle(this)

  val environment = mutableMapOf<String, String>()

  val environmentImage: BufferedImage? = config.environmentSize?.let { loadEnvironmentImage(it) }

  @Volatile var extendedControlsVisible = false

  @Volatile
  var frameNumber: UInt = 0u
    private set

  /** Ids of snapshots that were created by calling the [createIncompatibleSnapshot] method. */
  private val incompatibleSnapshots = ConcurrentCollectionFactory.createConcurrentSet<String>()

  /** The ID of the last loaded snapshot. */
  @Volatile private var lastLoadedSnapshot: String? = null

  /** The [BootMode] passed to the most recent [start] call, or null if none was specified. */
  @Volatile
  var lastBootMode: BootMode? = null
    private set

  val serialPort: Int
    get() = grpcPort - 3000 // Just like a real emulator.

  val serialNumber: String
    get() = "emulator-$serialPort"

  var pairedDevice: FakeEmulator? = null
    set(value) {
      if (field != value) {
        require(
          value == null ||
            deviceType == DeviceType.AI_GLASSES && value.deviceType == DeviceType.HANDHELD ||
            deviceType == DeviceType.HANDHELD && value.deviceType == DeviceType.AI_GLASSES
        )
        field?.pairedDevice = null
        field = value
        deviceHandle.setPair(value?.deviceId)
        value?.pairedDevice = this
      }
    }

  val grpcCallLog = LinkedBlockingDeque<GrpcCallRecord>()
  private val grpcSemaphore = Semaphore(Int.MAX_VALUE)
  private val grpcCallHandlers = ConcurrentHashMap<String, (Any?) -> Status>()

  /** Starts the Emulator. The Emulator is fully initialized when the method returns. */
  fun start(standalone: Boolean = false, bootMode: BootMode? = null) {
    synchronized(lifeCycleLock) {
      pid += 10000
      lastBootMode = bootMode
      val snapshotId =
        when (bootMode) {
          ColdBoot -> null
          is BootSnapshot -> bootMode.snapshot
          QuickBoot,
          null -> {
            val keysToExtract = setOf("fastboot.chosenSnapshotFile", "fastboot.forceChosenSnapshotBoot", "fastboot.forceFastBoot")
            val map = readKeyValueFile(avdFolder.resolve("config.ini"), keysToExtract)
            when {
              map["fastboot.forceFastBoot"] == "yes" -> "default_boot"
              map["fastboot.forceChosenSnapshotBoot"] == "yes" -> map["fastboot.chosenSnapshotFile"]
              else -> null
            }
          }
        }
      lastLoadedSnapshot = if (snapshotId.isNullOrBlank() || snapshotId in incompatibleSnapshots) null else snapshotId

      startTime = System.currentTimeMillis()
      grpcCallLog.clear()
      grpcServer = createAndStartGrpcServer()
      writeKeyValueFile(registrationFile, registrationContent(standalone))
    }
    createProcessHandle(standalone)
  }

  private fun registrationContent(standalone: Boolean): Map<String, String> {
    val embeddedFlags =
      if (standalone) {
        ""
      } else {
        val windowFlags =
          if (StudioFlags.EMBEDDED_EMULATOR_EXTENDED_CONTROLS_IN_STUDIO.get()) """"-tag" "Studio"""" else """"-qt-hide-window""""
        """ $windowFlags "-grpc-use-token" "-idle-grpc-timeout" "300""""
      }
    val id = avdFolder.fileName.toString().removeSuffix(".avd")
    val binary = if (classicQemu) "/emulator_home/qemu/linux-x86_64/qemu-system-x86_64" else "/emulator_home/fake_emulator"

    return mapOf(
      "port.serial" to serialPort.toString(),
      "port.adb" to (serialPort + 1).toString(),
      "avd.name" to avdName,
      "avd.dir" to avdFolder.toString(),
      "avd.id" to id,
      "cmdline" to """"$binary" "-netdelay" "none" "-netspeed" "full" "-avd" "$id" $embeddedFlags""".trimEnd(),
      "grpc.port" to grpcPort.toString(),
      "grpc.token" to "RmFrZSBnUlBDIHRva2Vu",
    )
  }

  /** Stops the Emulator. The Emulator is completely shut down when the method returns. */
  fun stop() {
    synchronized(lifeCycleLock) {
      if (startTime != 0L) {
        try {
          Files.delete(registrationFile)
        } catch (_: NoSuchFileException) {}
        if (grpcSemaphore.availablePermits() == 0) {
          resumeGrpc()
        }
        stopGrpcServer()
        startTime = 0
      }
    }
    destroyProcessHandle()
  }

  /** Simulates an emulator crash. The Emulator is terminated but the registration file in not deleted. */
  fun crash() {
    synchronized(lifeCycleLock) {
      if (startTime != 0L) {
        if (grpcSemaphore.availablePermits() == 0) {
          resumeGrpc()
        }
        stopGrpcServer()
        startTime = 0
      }
    }
    destroyProcessHandle()
  }

  private fun createProcessHandle(standalone: Boolean) {
    val processHandle = ProcessHandleProvider.getProcessHandle(pid)
    if (processHandle is FakeProcessHandle) {
      val runType = if (standalone) RunType.STANDALONE else RunType.EMBEDDED
      RunningAvdTracker.getInstance().started(avdFolder, processHandle, runType, isLaunchedByThisProcess = true)
    }
  }

  private fun destroyProcessHandle() {
    val processHandle = RunningAvdTracker.getInstance().runningAvds[avdFolder]?.processHandle
    (processHandle as? FakeProcessHandle)?.destroy()
  }

  private fun stopGrpcServer() {
    grpcServer?.shutdownNow()
    try {
      grpcServer?.awaitTermination(10, TimeUnit.SECONDS)
    } catch (_: InterruptedException) {
      thisLogger().error("Interrupted while waiting for the emulator gRPC server to terminate")
    }
    grpcServer = null
    screenshotStreamObserver = null
    screenshotStreamRequest = null
    clipboardStreamObserver = null
    notificationStreamObserver = null
    animationStateStreamObserver = null
    phoneEventStreamObserver = null
    carEventStreamObserver = null
    pendingCarEventStreamObserver = null
    nextRawCarEventFrame.set(null)
    vehicleEventStreamObserver = null
  }

  /** Adds, removes, updates secondary displays. */
  suspend fun changeSecondaryDisplays(secondaryDisplays: List<DisplayConfiguration>) {
    coroutineDispatcher.invoke {
      updateSecondaryDisplays(secondaryDisplays)
    }
  }

  private fun updateSecondaryDisplays(secondaryDisplays: List<DisplayConfiguration>) {
    val newDisplays = ArrayList<DisplayConfiguration>(secondaryDisplays.size + 1)
    newDisplays.add(displays[0])
    for (display in secondaryDisplays) {
      if (display.display != PRIMARY_DISPLAY_ID) {
        newDisplays.add(display)
      }
    }
    if (newDisplays != displays) {
      displays = newDisplays
      val notificationObserver = notificationStreamObserver ?: return
      val displayConfigurations = DisplayConfigurations.newBuilder().addAllDisplays(displays).setUserConfigurable(3).setMaxDisplays(11)
      val notification = DisplayConfigurationsChangedNotification.newBuilder().setDisplayConfigurations(displayConfigurations)
      val response = Notification.newBuilder().setDisplayConfigurationsChangedNotification(notification).build()
      notificationObserver.sendStreamingResponse(response)
    }
  }

  /** Folds/unfolds the primary display. */
  fun setPosture(posture: PostureValue) {
    executor.submit { devicePosture = posture }.get()
  }

  /**
   * Waits for the next gRPC call while dispatching UI events. Returns the next gRPC call and removes it from the queue of recorded calls.
   * Throws TimeoutException if the call is not recorded within the specified timeout.
   */
  @UiThread
  @Throws(TimeoutException::class)
  fun getNextGrpcCall(timeout: Duration, filter: Predicate<GrpcCallRecord> = DEFAULT_CALL_FILTER): GrpcCallRecord =
    grpcCallLog.get(timeout, filter)

  /** Clears the gRPC call log. */
  @UiThread
  fun clearGrpcCallLog() {
    grpcCallLog.clear()
  }

  fun pauseGrpc() {
    grpcSemaphore.drainPermits()
  }

  fun resumeGrpc() {
    val delta = Int.MAX_VALUE - grpcSemaphore.availablePermits()
    if (delta > 0) {
      grpcSemaphore.release(delta)
    }
  }

  /**
   * Registers a handler invoked before executing the specified gRPC [method]. If [handler] returns a non-OK [Status], the call fails with
   * that status without invoking the service implementation. Passing null removes the handler.
   */
  fun <ReqT> setGrpcCallHandler(method: MethodDescriptor<ReqT, *>, handler: ((ReqT) -> Status)?) {
    if (handler == null) {
      grpcCallHandlers.remove(method.fullMethodName)
    } else {
      @Suppress("UNCHECKED_CAST")
      grpcCallHandlers[method.fullMethodName] = handler as (Any?) -> Status
    }
  }

  /** Simulates failure of the specified gRPC [method] with [status], or clears the failure if [status] is [Status.OK] or null. */
  fun failGrpcCall(method: MethodDescriptor<*, *>, status: Status?) {
    if (status == null || status.isOk) {
      grpcCallHandlers.remove(method.fullMethodName)
    } else {
      grpcCallHandlers[method.fullMethodName] = { status }
    }
  }

  /** Removes all handlers registered via [setGrpcCallHandler] or [failGrpcCall]. */
  fun clearGrpcCallHandlers() {
    grpcCallHandlers.clear()
  }

  private fun createAndStartGrpcServer(): Server {
    return InProcessServerBuilder.forName(grpcServerName(grpcPort))
      .executor(AppExecutorUtil.createBoundedApplicationPoolExecutor("FakeEmulator-gRPC", 1))
      .addService(ServerInterceptors.intercept(EmulatorControllerService(executor), LoggingInterceptor()))
      .addService(ServerInterceptors.intercept(EmulatorSnapshotService(executor), LoggingInterceptor()))
      .addService(ServerInterceptors.intercept(UiControllerService(executor), LoggingInterceptor()))
      .addService(ServerInterceptors.intercept(ModemService(executor), LoggingInterceptor()))
      .addService(ServerInterceptors.intercept(VirtualSceneService(executor), LoggingInterceptor()))
      .addService(ServerInterceptors.intercept(createCarServiceDefinition(CarService(executor)), LoggingInterceptor()))
      .addService(ServerInterceptors.intercept(VehicleService(executor), LoggingInterceptor()))
      .build()
      .start()
  }

  private fun loadEnvironmentImage(size: Dimension): BufferedImage {
    val environmentFile = getDeviceArtFolder().resolve("ai_glasses_device/study-360.jpg")
    val image = environmentFile.readImage()
    val w = size.width
    val h = size.height
    val scale = max(w.toDouble() / image.width, h.toDouble() / image.height)
    val scaledImage = scale(image, scale)
    return getCroppedImage(scaledImage, Rectangle((scaledImage.width - w) / 2, (scaledImage.height - h) / 2, w, h), -1)
  }

  private fun drawDisplayImage(size: Dimension, displayId: Int): BufferedImage {
    val image = BufferedImage(size.width, size.height, TYPE_INT_ARGB)
    val g = image.createGraphics()
    g.paint = Color.WHITE
    g.fillRect(0, 0, size.width, size.height) // Fill with white to avoid partial transparency due to antialiasing.
    val hints = RenderingHints(mapOf(KEY_ANTIALIASING to VALUE_ANTIALIAS_ON, KEY_RENDERING to VALUE_RENDER_QUALITY))
    g.setRenderingHints(hints)
    val n = 10
    val m = 10
    val w = size.width.toDouble() / n
    val h = size.height.toDouble() / m
    val colorScheme = COLOR_SCHEMES[displayId]
    val startColor1 = colorScheme.start1
    val endColor1 = colorScheme.end1
    val startColor2 = colorScheme.start2
    val endColor2 = colorScheme.end2
    for (i in 0 until n) {
      for (j in 0 until m) {
        val x = w * i
        val y = h * j
        val triangle1 =
          Path2D.Double().apply {
            moveTo(x, y)
            lineTo(x + w, y)
            lineTo(x, y + h)
            closePath()
          }
        val triangle2 =
          Path2D.Double().apply {
            moveTo(x + w, y + h)
            lineTo(x + w, y)
            lineTo(x, y + h)
            closePath()
          }
        g.paint = interpolate(startColor1, endColor1, i.toDouble() / (n - 1))
        g.fill(triangle1)
        g.paint = interpolate(startColor2, endColor2, j.toDouble() / (m - 1))
        g.fill(triangle2)
      }
    }
    g.dispose()
    return image
  }

  fun createSnapshot(snapshotId: String) {
    val snapshotFolder = avdFolder.resolve("snapshots").resolve(snapshotId)
    Files.createDirectories(snapshotFolder)

    val image = drawDisplayImage(config.displaySize, 0)
    val screenshotFile = snapshotFolder.resolve("screenshot.png")
    image.writeImage("PNG", screenshotFile)

    val snapshotMessage =
      Snapshot.newBuilder()
        .addImages(SnapshotImage.getDefaultInstance()) // Need an image for the snapshot to be considered valid.
        .setCreationTime(TimeUnit.MILLISECONDS.toSeconds(System.currentTimeMillis()))
        .build()
    val snapshotFile = snapshotFolder.resolve("snapshot.pb")
    Files.newOutputStream(snapshotFile, CREATE).use { stream ->
      val codedStream = CodedOutputStream.newInstance(stream)
      snapshotMessage.writeTo(codedStream)
      codedStream.flush()
    }
  }

  fun createIncompatibleSnapshot(snapshotId: String) {
    createSnapshot(snapshotId)
    incompatibleSnapshots.add(snapshotId)
  }

  private fun sendEmptyResponse(responseObserver: StreamObserver<Empty>) {
    sendResponse(responseObserver, Empty.getDefaultInstance())
  }

  private fun <T> sendResponse(responseObserver: StreamObserver<T>, response: T) {
    try {
      responseObserver.onNext(response)
      responseObserver.onCompleted()
    } catch (e: StatusRuntimeException) {
      if (e.status.code != Status.Code.CANCELLED) {
        throw e
      }
    }
  }

  private fun <T> StreamObserver<T>.sendStreamingResponse(response: T) {
    try {
      onNext(response)
    } catch (e: StatusRuntimeException) {
      if (e.status.code != Status.Code.CANCELLED) {
        throw e
      }
    }
  }

  private fun sendScreenshot(request: ImageFormat, responseObserver: StreamObserver<Image>) {
    val displayId = request.display
    val image = environmentImage?.let { createScreenshotImage(request, displayId, it) } ?: createScreenshotImage(request, displayId)
    val rotatedImage = rotateByQuadrants(image, displayRotation.number)
    val imageBytes = ByteArray(rotatedImage.width * rotatedImage.height * 3)
    var i = 0
    for (y in 0 until rotatedImage.height) {
      for (x in 0 until rotatedImage.width) {
        val rgb = rotatedImage.getRGB(x, y)
        imageBytes[i++] = (rgb ushr 16).toByte()
        imageBytes[i++] = (rgb ushr 8).toByte()
        imageBytes[i++] = rgb.toByte()
      }
    }

    val imageFormat =
      ImageFormat.newBuilder()
        .setFormat(ImgFormat.RGB888)
        .setWidth(rotatedImage.width)
        .setHeight(rotatedImage.height)
        .setRotation(Rotation.newBuilder().setRotation(displayRotation))
    foldedDisplay?.let { imageFormat.foldedDisplay = it }
    displayMode?.let { imageFormat.displayMode = it.displayModeId }

    val response = Image.newBuilder().setImage(ByteString.copyFrom(imageBytes)).setFormat(imageFormat).setSeq((++frameNumber).toInt())
    responseObserver.sendStreamingResponse(response.build())
  }

  private fun getScaledAndRotatedDisplaySize(width: Int, height: Int, displayId: Int): Dimension {
    val display = displays.find { it.display == displayId } ?: throw IllegalArgumentException()
    var displayWidth = display.width
    var displayHeight = display.height
    if (displayId == PRIMARY_DISPLAY_ID) {
      displayMode?.let {
        displayWidth = it.width
        displayHeight = it.height
      }
      foldedDisplay?.let {
        displayWidth = it.width
        displayHeight = it.height
      }
    }
    return computeConstrainedSize(displayWidth, displayHeight, displayRotation.number, width, height)
  }

  private fun createVirtualSceneCameraNotification(cameraActive: Boolean, displayId: Int): Notification =
    Notification.newBuilder().setCameraNotification(CameraNotification.newBuilder().setActive(cameraActive).setDisplay(displayId)).build()

  private fun createPostureNotification(posture: PostureValue): Notification =
    Notification.newBuilder().setPosture(Posture.newBuilder().setValue(posture)).build()

  private fun readDisplayRegion(avdFolder: Path): FoldedDisplay? {
    val configIniFile = avdFolder.resolve("config.ini")
    val configIni = readKeyValueFile(configIniFile)
    val width = parseInt(configIni["hw.displayRegion.0.1.width"], 0)
    val height = parseInt(configIni["hw.displayRegion.0.1.height"], 0)
    if (width == 0 || height == 0) {
      return null
    }
    val x = parseInt(configIni["hw.displayRegion.0.1.xOffset"], 0)
    val y = parseInt(configIni["hw.displayRegion.0.1.yOffset"], 0)
    return FoldedDisplay.newBuilder().setWidth(width).setHeight(height).setXOffset(x).setYOffset(y).build()
  }

  private inline fun <T> Semaphore.withPermit(action: () -> T): T {
    acquire()
    try {
      return action()
    } finally {
      release()
    }
  }

  private inner class EmulatorControllerService(private val executor: ExecutorService) :
    EmulatorControllerGrpc.EmulatorControllerImplBase() {

    override fun setPhysicalModel(request: PhysicalModelValue, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        val target = request.target
        val value = request.value
        when (target) {
          PhysicalType.ROTATION -> {
            if (value.dataCount >= 3) {
              deviceRotation = listOf(value.getData(0), value.getData(1), value.getData(2))
              val zAngle = value.getData(2)
              displayRotation = SkinRotation.forNumber(normalizedRotation((zAngle / 90).roundToInt()))
            }
          }
          PhysicalType.POSITION -> {
            if (value.dataCount >= 3) {
              devicePosition = listOf(value.getData(0), value.getData(1), value.getData(2))
            }
          }
          PhysicalType.POSTURE -> {
            if (value.dataCount >= 1) {
              PostureValue.forNumber(value.getData(0).roundToInt())?.let { posture ->
                devicePosture = posture
                config.postures
                  .find { it.posture == posture }
                  ?.let { descriptor ->
                    val v = postureDefaultValue(descriptor, config.postures).toFloat()
                    if (descriptor.valueType == PostureDescriptor.ValueType.HINGE_ANGLE) {
                      hingeAngles = listOf(v)
                    } else {
                      rollablePercentages = listOf(v)
                    }
                  }
              }
            }
          }
          PhysicalType.HINGE_ANGLE0 -> {
            if (value.dataCount >= 1) {
              val angle = value.getData(0)
              hingeAngles = listOf(angle)
              findPosture(PostureDescriptor.ValueType.HINGE_ANGLE, angle)?.let { devicePosture = it }
            }
          }
          PhysicalType.ROLLABLE0 -> {
            if (value.dataCount >= 1) {
              val pct = value.getData(0)
              rollablePercentages = listOf(pct)
              findPosture(PostureDescriptor.ValueType.ROLL_PERCENTAGE, pct)?.let { devicePosture = it }
            }
          }
          PhysicalType.TEMPERATURE -> {
            if (value.dataCount >= 1) {
              ambientTemperature = value.getData(0)
            }
          }
          PhysicalType.MAGNETIC_FIELD -> {
            if (value.dataCount >= 3) {
              magneticField = listOf(value.getData(0), value.getData(1), value.getData(2))
            }
          }
          PhysicalType.PROXIMITY -> {
            if (value.dataCount >= 1) {
              proximity = value.getData(0)
            }
          }
          PhysicalType.LIGHT -> {
            if (value.dataCount >= 1) {
              light = value.getData(0)
            }
          }
          PhysicalType.PRESSURE -> {
            if (value.dataCount >= 1) {
              pressure = value.getData(0)
            }
          }
          PhysicalType.HUMIDITY -> {
            if (value.dataCount >= 1) {
              humidity = value.getData(0)
            }
          }
          PhysicalType.HEART_RATE -> {
            if (value.dataCount >= 1) {
              heartRate = value.getData(0)
            }
          }
          else -> {}
        }
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getPhysicalModel(request: PhysicalModelValue, responseObserver: StreamObserver<PhysicalModelValue>) {
      executor.execute {
        val result =
          when (request.target) {
            PhysicalType.ROTATION -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.ROTATION)
                .setValue(ParameterValue.newBuilder().addAllData(deviceRotation))
                .build()
            }
            PhysicalType.POSITION -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.POSITION)
                .setValue(ParameterValue.newBuilder().addAllData(devicePosition))
                .build()
            }
            PhysicalType.POSTURE -> {
              val posture = devicePosture ?: PostureValue.POSTURE_OPENED
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.POSTURE)
                .setValue(ParameterValue.newBuilder().addData(posture.number.toFloat()))
                .build()
            }
            PhysicalType.HINGE_ANGLE0 -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.HINGE_ANGLE0)
                .setValue(ParameterValue.newBuilder().addData(hingeAngles.getOrElse(0) { 0f }))
                .build()
            }
            PhysicalType.ROLLABLE0 -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.ROLLABLE0)
                .setValue(ParameterValue.newBuilder().addData(rollablePercentages.getOrElse(0) { 0f }))
                .build()
            }
            PhysicalType.TEMPERATURE -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.TEMPERATURE)
                .setValue(ParameterValue.newBuilder().addData(ambientTemperature))
                .build()
            }
            PhysicalType.MAGNETIC_FIELD -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.MAGNETIC_FIELD)
                .setValue(ParameterValue.newBuilder().addAllData(magneticField))
                .build()
            }
            PhysicalType.PROXIMITY -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.PROXIMITY)
                .setValue(ParameterValue.newBuilder().addData(proximity))
                .build()
            }
            PhysicalType.LIGHT -> {
              PhysicalModelValue.newBuilder().setTarget(PhysicalType.LIGHT).setValue(ParameterValue.newBuilder().addData(light)).build()
            }
            PhysicalType.PRESSURE -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.PRESSURE)
                .setValue(ParameterValue.newBuilder().addData(pressure))
                .build()
            }
            PhysicalType.HUMIDITY -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.HUMIDITY)
                .setValue(ParameterValue.newBuilder().addData(humidity))
                .build()
            }
            PhysicalType.HEART_RATE -> {
              PhysicalModelValue.newBuilder()
                .setTarget(PhysicalType.HEART_RATE)
                .setValue(ParameterValue.newBuilder().addData(heartRate))
                .build()
            }
            else -> PhysicalModelValue.getDefaultInstance()
          }
        sendResponse(responseObserver, result)
      }
    }

    override fun setSensor(request: SensorValue, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        overriddenSensors[request.target] = request.value.dataList
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getSensor(request: SensorValue, responseObserver: StreamObserver<SensorValue>) {
      executor.execute {
        val rot = deviceRotation
        val values =
          overriddenSensors[request.target]
            ?: when (request.target) {
              SensorType.ACCELERATION -> rotateByConjugate(rot, 0f, 9.81f, 0f)
              SensorType.GYROSCOPE -> listOf(0f, 0f, 0f)
              SensorType.MAGNETIC_FIELD ->
                rotateByConjugate(
                  rot,
                  magneticField.getOrElse(0) { 0f },
                  magneticField.getOrElse(1) { 5.9f },
                  magneticField.getOrElse(2) { -48.4f },
                )
              SensorType.ORIENTATION -> listOf(rot.getOrElse(0) { 0f }, rot.getOrElse(1) { 0f }, rot.getOrElse(2) { 0f })
              else -> emptyList()
            }
        val result = SensorValue.newBuilder().setTarget(request.target).setValue(ParameterValue.newBuilder().addAllData(values)).build()
        sendResponse(responseObserver, result)
      }
    }

    override fun setXrOptions(request: XrOptions, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        xrOptions = request
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getXrOptions(request: Empty, responseObserver: StreamObserver<XrOptions>) {
      executor.execute { sendResponse(responseObserver, xrOptions) }
    }

    override fun setEnvironment(request: Environment, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        environment.clear()
        environment.putAll(request.environmentMap)
        val newState =
          if (request.isVideo()) {
            SceneAnimationState.newBuilder()
              .setState(SceneAnimationState.State.STATE_PLAYING)
              .setPlaybackSpeed(1f)
              .setPlaybackPositionMs(0L)
              .setDurationMs(60_000L)
              .build()
          } else {
            SceneAnimationState.newBuilder().setState(SceneAnimationState.State.STATE_UNKNOWN).build()
          }
        environmentAnimationState = newState
        animationStateStreamObserver?.sendStreamingResponse(newState)
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getEnvironment(request: Empty, responseObserver: StreamObserver<Environment>) {
      executor.execute {
        val response = Environment.newBuilder().putAllEnvironment(environment).build()
        sendResponse(responseObserver, response)
      }
    }

    override fun setAnimationState(request: SetAnimationStateRequest, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        val builder = environmentAnimationState.toBuilder()
        if (request.hasState()) {
          val update = request.state
          if (update.hasState()) {
            builder.state = update.state
          }
          if (update.hasPlaybackSpeed()) {
            builder.playbackSpeed = update.playbackSpeed
          }
          if (update.hasPlaybackPositionMs()) {
            builder.playbackPositionMs = update.playbackPositionMs
          }
        }
        val newState = builder.build()
        environmentAnimationState = newState
        animationStateStreamObserver?.sendStreamingResponse(newState)
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getAnimationState(request: AnimationStateTarget, responseObserver: StreamObserver<SceneAnimationState>) {
      executor.execute { sendResponse(responseObserver, environmentAnimationState) }
    }

    override fun streamAnimationState(request: AnimationStateTarget, responseObserver: StreamObserver<SceneAnimationState>) {
      executor.execute {
        animationStateStreamObserver = responseObserver
        responseObserver.sendStreamingResponse(environmentAnimationState)
      }
    }

    override fun setMicrophoneState(request: MicrophoneState, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        microphoneState = request
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getMicrophoneState(request: Empty, responseObserver: StreamObserver<MicrophoneState>) {
      executor.execute { sendResponse(responseObserver, microphoneState) }
    }

    private fun findPosture(valueType: PostureDescriptor.ValueType, value: Float): PostureValue? =
      config.postures.find { it.valueType == valueType && it.minValue <= value && value <= it.maxValue }?.posture

    private fun postureDefaultValue(posture: PostureDescriptor, postures: List<PostureDescriptor>): Double {
      val minValue = postures.minOfOrNull { it.minValue } ?: Double.MAX_VALUE
      val maxValue = postures.maxOfOrNull { it.maxValue } ?: Double.MIN_VALUE
      return when {
        posture.minValue == minValue -> minValue
        posture.maxValue == maxValue -> maxValue
        else -> (posture.minValue + posture.maxValue) / 2
      }
    }

    private fun rotateByConjugate(eulerDeg: List<Float>, vx: Float, vy: Float, vz: Float): List<Float> {
      val hx = Math.toRadians((eulerDeg.getOrElse(0) { 0f } * 0.5f).toDouble()).toFloat()
      val hy = Math.toRadians((eulerDeg.getOrElse(1) { 0f } * 0.5f).toDouble()).toFloat()
      val hz = Math.toRadians((eulerDeg.getOrElse(2) { 0f } * 0.5f).toDouble()).toFloat()
      val cx = cos(hx)
      val sx = sin(hx)
      val cy = cos(hy)
      val sy = sin(hy)
      val cz = cos(hz)
      val sz = sin(hz)
      // q = quatX(x) * quatY(y) * quatZ(z), conjugate(q) = (-q.x, -q.y, -q.z, q.w)
      val qw = cx * cy * cz - sx * sy * sz
      val qx = -(sx * cy * cz + cx * sy * sz)
      val qy = -(cx * sy * cz - sx * cy * sz)
      val qz = -(cx * cy * sz + sx * sy * cz)
      // v' = v + 2 * cross(q.xyz, cross(q.xyz, v) + qw * v)
      val tx = 2f * (qy * vz - qz * vy)
      val ty = 2f * (qz * vx - qx * vz)
      val tz = 2f * (qx * vy - qy * vx)
      val rx = vx + qw * tx + (qy * tz - qz * ty)
      val ry = vy + qw * ty + (qz * tx - qx * tz)
      val rz = vz + qw * tz + (qx * ty - qy * tx)
      return listOf(rx, ry, rz)
    }

    override fun getStatus(request: Empty, responseObserver: StreamObserver<EmulatorStatus>) {
      executor.execute {
        val response = EmulatorStatus.newBuilder().setUptime(System.currentTimeMillis() - startTime).setBooted(true).build()
        sendResponse(responseObserver, response)
      }
    }

    override fun getClipboard(request: Empty, responseObserver: StreamObserver<ClipData>) {
      executor.execute {
        val response = ClipData.newBuilder().setText(clipboardInternal.get()).build()
        sendResponse(responseObserver, response)
      }
    }

    override fun setBattery(request: BatteryState, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        batteryStatus = request
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getBattery(request: Empty, responseObserver: StreamObserver<BatteryState>) {
      executor.execute { sendResponse(responseObserver, batteryStatus) }
    }

    override fun setGps(request: GpsState, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        val previous = gpsLocation
        gpsLocation =
          if (!request.hasSignalEnabled() && previous.hasSignalEnabled()) {
            request.toBuilder().setSignalEnabled(previous.signalEnabled).build()
          } else {
            request
          }
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getGps(request: Empty, responseObserver: StreamObserver<GpsState>) {
      executor.execute { sendResponse(responseObserver, gpsLocation) }
    }

    override fun sendSms(request: SmsMessage, responseObserver: StreamObserver<PhoneResponse>) {
      executor.execute { sendResponse(responseObserver, PhoneResponse.getDefaultInstance()) }
    }

    override fun sendFingerprint(request: Fingerprint, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        fingerprint = request
        sendEmptyResponse(responseObserver)
      }
    }

    override fun setClipboard(request: ClipData, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        clipboardInternal.set(request.text)
        sendEmptyResponse(responseObserver)
      }
    }

    override fun streamClipboard(request: Empty, responseObserver: StreamObserver<ClipData>) {
      executor.execute {
        clipboardStreamObserver = responseObserver
        val response = ClipData.newBuilder().setText(clipboardInternal.get()).build()
        responseObserver.sendStreamingResponse(response)
      }
    }

    override fun streamNotification(request: Empty, responseObserver: StreamObserver<Notification>) {
      executor.execute {
        notificationStreamObserver = responseObserver
        if (virtualSceneCameraActive) {
          responseObserver.sendStreamingResponse(createVirtualSceneCameraNotification(true, PRIMARY_DISPLAY_ID))
        }
        devicePosture?.let { responseObserver.sendStreamingResponse(createPostureNotification(it)) }
        if (config.deviceType == DeviceType.XR_HEADSET) {
          responseObserver.sendStreamingResponse(Notification.newBuilder().setXrOptions(xrOptions).build())
        }
        responseObserver.sendStreamingResponse(Notification.newBuilder().setMicrophoneState(microphoneState).build())
        for (led in ledStates.values) {
          responseObserver.sendStreamingResponse(Notification.newBuilder().setLedIndicator(led).build())
        }
        for (powerMode in displayPowerModes.values) {
          responseObserver.sendStreamingResponse(Notification.newBuilder().setDisplayPowerMode(powerMode).build())
        }
      }
    }

    override fun getDisplayConfigurations(request: Empty, responseObserver: StreamObserver<DisplayConfigurations>) {
      executor.execute {
        val response = DisplayConfigurations.newBuilder().addAllDisplays(displays).setUserConfigurable(3).setMaxDisplays(11).build()
        sendResponse(responseObserver, response)
      }
    }

    override fun setDisplayConfigurations(request: DisplayConfigurations, responseObserver: StreamObserver<DisplayConfigurations>) {
      executor.execute {
        updateSecondaryDisplays(request.displaysList)
        val response = DisplayConfigurations.newBuilder().addAllDisplays(displays).setUserConfigurable(3).setMaxDisplays(11).build()
        sendResponse(responseObserver, response)
      }
    }

    override fun getDisplayMode(request: Empty, responseObserver: StreamObserver<DisplayModeMessage>) {
      executor.execute {
        val currentMode = displayMode
        if (currentMode != null) {
          val response = DisplayModeMessage.newBuilder().setValue(currentMode.displayModeId).build()
          sendResponse(responseObserver, response)
        } else {
          responseObserver.onError(Status.FAILED_PRECONDITION.withDescription("AVD is not resizable").asRuntimeException())
        }
      }
    }

    override fun setDisplayMode(request: DisplayModeMessage, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        val changed = displayMode?.displayModeId != request.value
        displayMode = config.displayModes.firstOrNull { it.displayModeId == request.value }
        sendEmptyResponse(responseObserver)
        if (changed) {
          val screenshotObserver = screenshotStreamObserver ?: return@execute
          val screenshotRequest = screenshotStreamRequest ?: return@execute
          sendScreenshot(screenshotRequest, screenshotObserver)
        }
      }
    }

    override fun sendKey(request: KeyboardEvent, responseObserver: StreamObserver<Empty>) {
      executor.execute { sendEmptyResponse(responseObserver) }
    }

    override fun sendMouse(request: MouseEvent, responseObserver: StreamObserver<Empty>) {
      executor.execute { sendEmptyResponse(responseObserver) }
    }

    override fun sendTouch(request: TouchEvent, responseObserver: StreamObserver<Empty>) {
      executor.execute { sendEmptyResponse(responseObserver) }
    }

    override fun streamInputEvent(responseObserver: StreamObserver<Empty>): StreamObserver<InputEvent> {
      return object : EmptyStreamObserver<InputEvent>() {
        override fun onCompleted() {
          executor.execute { sendEmptyResponse(responseObserver) }
        }
      }
    }

    override fun getVmState(request: Empty, responseObserver: StreamObserver<VmRunState>) {
      executor.execute {
        val response = VmRunState.newBuilder().setState(VmRunState.RunState.RUNNING).build()
        sendResponse(responseObserver, response)
      }
    }

    override fun getHostCameras(request: Empty, responseObserver: StreamObserver<CameraList>) {
      executor.execute { sendResponse(responseObserver, hostCameras) }
    }

    override fun setVmState(request: VmRunState, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        sendEmptyResponse(responseObserver)
        if (request.state == VmRunState.RunState.SHUTDOWN) {
          stop()
        }
      }
    }

    override fun rotateVirtualSceneCamera(request: RotationRadian, responseObserver: StreamObserver<Empty>) {
      executor.execute { sendEmptyResponse(responseObserver) }
    }

    override fun setVirtualSceneCameraVelocity(request: Velocity, responseObserver: StreamObserver<Empty>) {
      executor.execute { sendEmptyResponse(responseObserver) }
    }

    override fun getScreenshot(request: ImageFormat, responseObserver: StreamObserver<Image>) {
      executor.execute {
        val displayId = request.display
        val image = createScreenshotImage(request, displayId)
        val stream = ByteArrayOutputStream()
        ImageIO.write(image, "PNG", stream)

        val imageFormat =
          ImageFormat.newBuilder()
            .setFormat(ImgFormat.PNG)
            .setWidth(image.width)
            .setHeight(image.height)
            .setRotation(Rotation.newBuilder().setRotation(displayRotation))
        displayMode?.let { imageFormat.displayMode = it.displayModeId }

        val response = Image.newBuilder().setImage(ByteString.copyFrom(stream.toByteArray())).setFormat(imageFormat)
        sendResponse(responseObserver, response.build())
      }
    }

    override fun streamScreenshot(request: ImageFormat, responseObserver: StreamObserver<Image>) {
      executor.execute {
        screenshotStreamObserver = responseObserver
        screenshotStreamRequest = request
        sendScreenshot(request, responseObserver)
      }
    }
  }

  private fun createScreenshotImage(request: ImageFormat, displayId: Int): BufferedImage {
    val size = getScaledAndRotatedDisplaySize(request.width, request.height, displayId)
    return drawDisplayImage(size, displayId)
  }

  /** Create a screenshot image overlayed on top of the environment background. */
  private fun createScreenshotImage(request: ImageFormat, displayId: Int, environmentImage: BufferedImage): BufferedImage {
    if (displayId != PRIMARY_DISPLAY_ID) {
      return createScreenshotImage(request, displayId)
    }
    val size = computeConstrainedSize(environmentImage.width, environmentImage.height, 0, request.width, request.height)
    val blendedImage = rotateByQuadrantsAndScale(environmentImage, 0, size.width, size.height)
    val scale = max(blendedImage.width, blendedImage.height).toDouble() / max(environmentImage.width, environmentImage.height)
    if (config.displayWidth > 0 && config.displayHeight > 0 && !isDisplayOff()) {
      val displayImageSize = config.displaySize.scaled(scale)
      val displayImage = drawDisplayImage(displayImageSize, PRIMARY_DISPLAY_ID)
      val x = (blendedImage.width - displayImageSize.width) / 2
      val y = (blendedImage.height - displayImageSize.height) / 2
      val croppedImage = getCroppedImage(blendedImage, Rectangle(x, y, displayImageSize.width, displayImageSize.height), TYPE_INT_ARGB)
      val blendedDisplayImage = screenBlend(croppedImage, displayImage)
      val g = blendedImage.createGraphics()
      g.drawImage(blendedDisplayImage, x, y, null)
      g.dispose()
    }
    return blendedImage
  }

  /** Blends two same-size opaque images using "screen" blending. See https://en.wikipedia.org/wiki/Blend_modes. */
  private fun screenBlend(image1: BufferedImage, image2: BufferedImage): BufferedImage {
    require(image1.width == image2.width && image1.height == image2.height)
    // This simple algorithm is sufficient for tests but production code would need to use the JavaCV library.
    val width = image1.width
    val height = image1.height
    val result = BufferedImage(width, height, TYPE_INT_ARGB)

    for (y in 0 until height) {
      for (x in 0 until width) {
        val rgb1: Int = image1.getRGB(x, y)
        val r1 = (rgb1 shr 16) and 0xFF
        val g1 = (rgb1 shr 8) and 0xFF
        val b1 = rgb1 and 0xFF

        val rgb2: Int = image2.getRGB(x, y)
        val r2 = (rgb2 shr 16) and 0xFF
        val g2 = (rgb2 shr 8) and 0xFF
        val b2 = rgb2 and 0xFF

        val r = screenBlendColor(r1, r2)
        val g = screenBlendColor(g1, g2)
        val b = screenBlendColor(b1, b2)

        result.setRGB(x, y, ALPHA_MASK or (r shl 16) or (g shl 8) or b)
      }
    }
    return result
  }

  private fun screenBlendColor(v1: Int, v2: Int): Int = 255 - (255 - v1) * (255 - v2) / 255

  private inner class EmulatorSnapshotService(private val executor: ExecutorService) : SnapshotServiceGrpc.SnapshotServiceImplBase() {

    override fun listSnapshots(request: SnapshotFilter, responseObserver: StreamObserver<SnapshotList>) {
      executor.execute {
        val response = SnapshotList.newBuilder()
        val snapshotsFolder = avdFolder.resolve("snapshots")
        try {
          Files.list(snapshotsFolder).use { stream ->
            stream.forEach { snapshotFolder ->
              val snapshotId = snapshotFolder.fileName.toString()
              val invalid = snapshotId in incompatibleSnapshots
              if (request.statusFilter == SnapshotFilter.LoadStatus.All || !invalid) {
                val snapshotProtoFile = snapshotFolder.resolve("snapshot.pb")
                val snapshotMessage = Files.newInputStream(snapshotProtoFile).use { Snapshot.parseFrom(it) }
                val snapshotDetails = SnapshotDetails.newBuilder()
                snapshotDetails.snapshotId = snapshotId
                snapshotDetails.status =
                  when {
                    invalid -> SnapshotDetails.LoadStatus.Incompatible
                    snapshotId == lastLoadedSnapshot -> SnapshotDetails.LoadStatus.Loaded
                    else -> SnapshotDetails.LoadStatus.Compatible
                  }
                val details = Snapshot.newBuilder()
                details.logicalName = snapshotMessage.logicalName
                details.description = snapshotMessage.description
                details.rotation = snapshotMessage.rotation
                details.creationTime = snapshotMessage.creationTime
                snapshotDetails.setDetails(details)
                response.addSnapshots(snapshotDetails)
              }
            }
          }
        } catch (_: NoSuchFileException) {
          // The "snapshots" folder hasn't been created yet - ignore to return an empty snapshot list.
        }

        sendResponse(responseObserver, response.build())
      }
    }

    override fun loadSnapshot(request: SnapshotPackage, responseObserver: StreamObserver<SnapshotPackage>) {
      executor.execute {
        val success = request.snapshotId !in incompatibleSnapshots
        if (success) {
          lastLoadedSnapshot = request.snapshotId
        }
        sendResponse(responseObserver, SnapshotPackage.newBuilder().setSuccess(success).build())
      }
    }

    override fun pushSnapshot(responseObserver: StreamObserver<SnapshotPackage>): StreamObserver<SnapshotPackage> {
      return object : EmptyStreamObserver<SnapshotPackage>() {
        override fun onCompleted() {
          sendResponse(responseObserver, SnapshotPackage.newBuilder().setSuccess(true).build())
        }
      }
    }

    override fun saveSnapshot(request: SnapshotPackage, responseObserver: StreamObserver<SnapshotPackage>) {
      executor.execute {
        createSnapshot(request.snapshotId)
        sendResponse(responseObserver, SnapshotPackage.newBuilder().setSuccess(true).build())
      }
    }
  }

  private inner class UiControllerService(private val executor: ExecutorService) : UiControllerGrpc.UiControllerImplBase() {

    override fun showExtendedControls(request: PaneEntry, responseObserver: StreamObserver<ExtendedControlsStatus>) {
      executor.execute {
        val changed = !extendedControlsVisible
        extendedControlsVisible = true
        sendResponse(responseObserver, ExtendedControlsStatus.newBuilder().setVisibilityChanged(changed).build())
      }
    }

    override fun closeExtendedControls(empty: Empty, responseObserver: StreamObserver<ExtendedControlsStatus>) {
      executor.execute {
        val changed = extendedControlsVisible
        extendedControlsVisible = false
        sendResponse(responseObserver, ExtendedControlsStatus.newBuilder().setVisibilityChanged(changed).build())
      }
    }

    override fun setUiTheme(themingStyle: ThemingStyle, responseObserver: StreamObserver<Empty>) {
      executor.execute { sendEmptyResponse(responseObserver) }
    }
  }

  private inner class ModemService(private val executor: ExecutorService) : ModemGrpc.ModemImplBase() {

    override fun setCellInfo(request: CellInfo, responseObserver: StreamObserver<CellInfo>) {
      executor.execute {
        cellInfo = request
        sendResponse(responseObserver, request)
      }
    }

    override fun getCellInfo(request: Empty, responseObserver: StreamObserver<CellInfo>) {
      executor.execute {
        sendResponse(responseObserver, cellInfo)
      }
    }

    override fun createCall(request: Call, responseObserver: StreamObserver<Call>) {
      executor.execute {
        val createdCall =
          Call.newBuilder()
            .setNumber(request.number)
            .setDirection(Call.CallDirection.CALL_DIRECTION_INBOUND)
            .setState(Call.CallState.CALL_STATE_INCOMING)
            .build()
        activeCalls = activeCalls.filter { it.number != request.number } + createdCall
        sendResponse(responseObserver, createdCall)
        notifyActiveCallsChanged()
      }
    }

    override fun updateCall(request: Call, responseObserver: StreamObserver<Call>) {
      executor.execute {
        val existing = activeCalls.find { it.number == request.number }
        if (existing == null) {
          responseObserver.onError(StatusRuntimeException(Status.NOT_FOUND.withDescription("Unable to find call ${request.number}")))
          return@execute
        }
        if (!classicQemu && request.state == Call.CallState.CALL_STATE_HELD && existing.state != Call.CallState.CALL_STATE_ACTIVE) {
          responseObserver.onError(
            StatusRuntimeException(Status.FAILED_PRECONDITION.withDescription("Call ${request.number} is not active"))
          )
          return@execute
        }
        val updated = existing.toBuilder().setState(request.state).build()
        activeCalls = activeCalls.map { if (it.number == request.number) updated else it }
        sendResponse(responseObserver, updated)
        notifyActiveCallsChanged()
      }
    }

    override fun deleteCall(request: Call, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        if (activeCalls.none { it.number == request.number }) {
          responseObserver.onError(StatusRuntimeException(Status.NOT_FOUND.withDescription("Unable to find call ${request.number}")))
          return@execute
        }
        activeCalls = activeCalls.filter { it.number != request.number }
        sendEmptyResponse(responseObserver)
        notifyActiveCallsChanged()
      }
    }

    override fun listCalls(request: Empty, responseObserver: StreamObserver<ActiveCalls>) {
      executor.execute {
        sendResponse(responseObserver, ActiveCalls.newBuilder().addAllCalls(activeCalls).build())
      }
    }

    override fun receiveSms(request: ModemSmsMessage, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        receivedSms = receivedSms + request
        sendEmptyResponse(responseObserver)
      }
    }

    override fun receivePhoneEvents(request: Empty, responseObserver: StreamObserver<PhoneEvent>) {
      val serverObserver = responseObserver as? ServerCallStreamObserver<PhoneEvent>
      serverObserver?.setOnCancelHandler {
        executor.execute {
          if (phoneEventStreamObserver === responseObserver) {
            phoneEventStreamObserver = null
          }
        }
      }
      executor.execute {
        if (serverObserver?.isCancelled != true) {
          phoneEventStreamObserver = responseObserver
        }
      }
    }
  }

  private fun notifyActiveCallsChanged() {
    val observer = phoneEventStreamObserver ?: return
    val event =
      PhoneEvent.newBuilder()
        .setType(PhoneEvent.PhoneEventType.PHONE_EVENT_TYPE_ACTIVE)
        .setActive(ActiveCalls.newBuilder().addAllCalls(activeCalls))
        .build()
    observer.sendStreamingResponse(event)
  }

  /** Sets the list of active calls without sending a phone event notification. */
  fun setActiveCalls(calls: List<Call>) {
    executor.submit { activeCalls = calls }.get()
  }

  /** Simulates a call state change on the device (e.g., answering an incoming call) and notifies listeners. */
  fun updateCallStateOnDevice(number: String, state: Call.CallState) {
    executor
      .submit {
        activeCalls = activeCalls.map { if (it.number == number) it.toBuilder().setState(state).build() else it }
        notifyActiveCallsChanged()
      }
      .get()
  }

  /** Simulates the device hanging up all active calls. */
  fun endAllCallsOnDevice() {
    executor
      .submit {
        activeCalls = emptyList()
        notifyActiveCallsChanged()
      }
      .get()
  }

  /** Fails the active phone event stream with [status], if any. */
  fun failPhoneEventStream(status: Status) {
    executor
      .submit {
        phoneEventStreamObserver?.onError(StatusRuntimeException(status))
        phoneEventStreamObserver = null
      }
      .get()
  }

  private inner class VirtualSceneService(private val executor: ExecutorService) : VirtualSceneServiceGrpc.VirtualSceneServiceImplBase() {

    override fun listPosters(request: Empty, responseObserver: StreamObserver<PosterList>) {
      executor.execute {
        sendResponse(responseObserver, PosterList.newBuilder().addAllPosters(posters.values).build())
      }
    }

    override fun setPoster(request: Poster, responseObserver: StreamObserver<Poster>) {
      executor.execute {
        val existing = posters[request.name] ?: Poster.newBuilder().setName(request.name).setMinWidth(0.2f).setMaxWidth(2.0f).build()
        val builder = existing.toBuilder().setScale(request.scale)
        val fileName = if (request.hasFileName()) request.fileName.value else null
        if (fileName != null && fileName.isEmpty() && !request.hasImage()) {
          builder.clearFileName()
          builder.clearImage()
        } else {
          val filePath = fileName?.takeIf { it.isNotEmpty() }?.let { runCatching { Path.of(it) }.getOrNull() }
          if (filePath != null && Files.isRegularFile(filePath) && Files.isReadable(filePath)) {
            builder.fileName = request.fileName
            try {
              builder.image = BytesValue.of(ByteString.copyFrom(Files.readAllBytes(filePath)))
            } catch (_: Exception) {
              builder.clearImage()
            }
          } else if (request.hasImage()) {
            builder.clearFileName()
            builder.image = request.image
          }
        }
        val updated = builder.build()
        posters = posters + (request.name to updated)
        sendResponse(responseObserver, updated.toBuilder().clearFileName().clearImage().build())
      }
    }

    override fun getAnimationState(request: Empty, responseObserver: StreamObserver<AnimationState>) {
      executor.execute {
        sendResponse(responseObserver, animationState)
      }
    }

    override fun setAnimationState(request: AnimationState, responseObserver: StreamObserver<AnimationState>) {
      executor.execute {
        animationState = request
        sendResponse(responseObserver, animationState)
      }
    }

    override fun reloadEnvironment(request: ReloadEnvironmentRequest, responseObserver: StreamObserver<ReloadEnvironmentResponse>) {
      executor.execute {
        sendResponse(responseObserver, ReloadEnvironmentResponse.getDefaultInstance())
      }
    }
  }

  /** Returns the current overridden sensor data for [sensorType], or null if not overridden via `setSensor`. */
  fun getSensorOverride(sensorType: SensorType): List<Float>? = overriddenSensors[sensorType]

  /** Returns the current stored [VehiclePropValue] for `(propId, areaId)`, or null if unavailable. */
  fun getVehicleProperty(propId: Int, areaId: Int = 0): VehiclePropValue? = vehicleProperties[propId to areaId]

  /** Simulates a VHAL property update originating on the guest device and notifies active stream listeners. */
  fun setVehiclePropertyOnDevice(propValue: VehiclePropValue) {
    executor.submit { updateVehicleProperty(propValue) }.get()
  }

  /** Stores the given VHAL property value and notifies active stream listeners. */
  private fun updateVehicleProperty(propValue: VehiclePropValue) {
    val stored = if (propValue.hasStatus()) propValue else propValue.toBuilder().setStatus(VehiclePropStatus.AVAILABLE).build()
    vehicleProperties[stored.prop to stored.areaId] = stored
    sendCarEventMessage(
      VehicleHalMessage.newBuilder().setMsgType(MsgType.SET_PROPERTY_ASYNC).setStatus(VhalStatus.RESULT_OK).addValue(stored).build()
    )
    sendVehicleEvent(stored)
  }

  private fun sendVehicleEvent(propValue: VehiclePropValue) {
    vehicleEventStreamObserver?.sendStreamingResponse(
      VehicleEvent.newBuilder().setPropertyChangeEvent(propValue.toVehicleServicePropValue()).build()
    )
  }

  /** Completes registration of a deferred car event stream, if any. */
  fun completePendingCarEventStreamRegistration() {
    executor
      .submit {
        pendingCarEventStreamObserver?.let {
          carEventStreamObserver = it
          pendingCarEventStreamObserver = null
        }
      }
      .get()
  }

  /** Fails the active car event stream with [status], if any. */
  fun failCarEventStream(status: Status) {
    executor
      .submit {
        carEventStreamObserver?.onError(StatusRuntimeException(status))
        carEventStreamObserver = null
      }
      .get()
  }

  /** Emits a raw VHAL [VehicleHalMessage] on the active car event stream, if any. */
  fun emitCarEventMessage(emulatorMessage: VehicleHalMessage) {
    executor.execute { sendCarEventMessage(emulatorMessage) }
  }

  /** Emits a raw wire-encoded [CarEvent] frame on the active car event stream, if any. */
  fun emitRawCarEventFrame(rawFrame: ByteArray) {
    executor
      .submit {
        if (carEventStreamEnabled) {
          nextRawCarEventFrame.set(rawFrame)
          try {
            carEventStreamObserver?.sendStreamingResponse(CarEvent.getDefaultInstance())
          } finally {
            nextRawCarEventFrame.set(null)
          }
        }
      }
      .get()
  }

  /** Emits an empty [CarEvent] (without `message` or `data`) on the active car event stream, if any. */
  fun emitEmptyCarEvent() {
    executor
      .submit {
        if (carEventStreamEnabled) {
          carEventStreamObserver?.sendStreamingResponse(CarEvent.getDefaultInstance())
        }
      }
      .get()
  }

  /** Emits a legacy [CarEvent] containing only the deprecated serialized `data` field (field 1). */
  fun emitLegacyCarEventMessage(emulatorMessage: VehicleHalMessage) {
    executor
      .submit {
        if (carEventStreamEnabled) {
          @Suppress("DEPRECATION")
          carEventStreamObserver?.sendStreamingResponse(CarEvent.newBuilder().setData(emulatorMessage.toByteString()).build())
        }
      }
      .get()
  }

  private fun sendCarEventMessage(emulatorMessage: VehicleHalMessage) {
    if (carEventStreamEnabled) {
      @Suppress("DEPRECATION")
      carEventStreamObserver?.sendStreamingResponse(
        CarEvent.newBuilder().setData(emulatorMessage.toByteString()).setMessage(emulatorMessage).build()
      )
    }
  }

  private fun createCarServiceDefinition(carService: CarService): ServerServiceDefinition {
    val base = carService.bindService()
    val receiveMethod = CarServiceGrpc.getReceiveCarEventsMethod()
    val customReceiveMethod =
      receiveMethod
        .toBuilder(
          receiveMethod.requestMarshaller,
          object : MethodDescriptor.Marshaller<CarEvent> {
            override fun stream(value: CarEvent): InputStream {
              val raw = nextRawCarEventFrame.getAndSet(null)
              return if (raw != null) ByteArrayInputStream(raw) else receiveMethod.responseMarshaller.stream(value)
            }

            override fun parse(stream: InputStream): CarEvent = receiveMethod.responseMarshaller.parse(stream)
          },
        )
        .build()
    val builder = ServerServiceDefinition.builder(base.serviceDescriptor.name)
    for (methodDef in base.methods) {
      if (methodDef.methodDescriptor.fullMethodName == receiveMethod.fullMethodName) {
        @Suppress("UNCHECKED_CAST")
        builder.addMethod(customReceiveMethod, methodDef.serverCallHandler as ServerCallHandler<Empty, CarEvent>)
      } else {
        @Suppress("UNCHECKED_CAST") builder.addMethod(methodDef as ServerMethodDefinition<Any, Any>)
      }
    }
    return builder.build()
  }

  private inner class CarService(private val executor: ExecutorService) : CarServiceGrpc.CarServiceImplBase() {

    override fun receiveCarEvents(request: Empty, responseObserver: StreamObserver<CarEvent>) {
      executor.execute {
        if (deferCarEventStreamRegistration) {
          pendingCarEventStreamObserver = responseObserver
        } else {
          carEventStreamObserver = responseObserver
        }
      }
    }

    override fun sendCarEvent(request: CarEvent, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        sendEmptyResponse(responseObserver)
        @Suppress("DEPRECATION")
        val emulatorMsg =
          when {
            request.hasMessage() -> request.getMessage()
            !request.data.isEmpty -> VehicleHalMessage.parseFrom(request.data)
            else -> null
          }
        if (emulatorMsg != null) {
          handleVehicleHalMessage(emulatorMsg)
        }
      }
    }

    private fun handleVehicleHalMessage(emulatorMsg: VehicleHalMessage) {
      if (carEventMessageHandler?.invoke(emulatorMsg) == true) {
        return
      }
      when (emulatorMsg.msgType) {
        MsgType.GET_CONFIG_CMD -> {
          val configs =
            emulatorMsg.propList.mapNotNull { getReq ->
              if (vehicleProperties.keys.any { (propId, _) -> propId == getReq.prop }) {
                VehiclePropConfig.newBuilder()
                  .setProp(getReq.prop)
                  .setAccess(3) // READ_WRITE
                  .setValueType(getReq.prop and 0x00ff0000)
                  .build()
              } else {
                null
              }
            }
          sendCarEventMessage(
            VehicleHalMessage.newBuilder()
              .setMsgType(MsgType.GET_CONFIG_RESP)
              .setStatus(if (configs.isNotEmpty()) VhalStatus.RESULT_OK else VhalStatus.ERROR_INVALID_PROPERTY)
              .addAllConfig(configs)
              .build()
          )
        }
        MsgType.GET_CONFIG_ALL_CMD -> {
          val configs =
            vehicleProperties.keys
              .map { (propId, _) -> propId }
              .distinct()
              .map { propId ->
                VehiclePropConfig.newBuilder()
                  .setProp(propId)
                  .setAccess(3) // READ_WRITE
                  .setValueType(propId and 0x00ff0000)
                  .build()
              }
          sendCarEventMessage(
            VehicleHalMessage.newBuilder()
              .setMsgType(MsgType.GET_CONFIG_ALL_RESP)
              .setStatus(VhalStatus.RESULT_OK)
              .addAllConfig(configs)
              .build()
          )
        }
        MsgType.GET_PROPERTY_ALL_CMD -> {
          sendCarEventMessage(
            VehicleHalMessage.newBuilder()
              .setMsgType(MsgType.GET_PROPERTY_ALL_RESP)
              .setStatus(VhalStatus.RESULT_OK)
              .addAllValue(vehicleProperties.values)
              .build()
          )
        }
        MsgType.GET_PROPERTY_CMD -> {
          val values =
            emulatorMsg.propList.map { getReq ->
              vehicleProperties[getReq.prop to getReq.areaId]
                ?: VehiclePropValue.newBuilder()
                  .setProp(getReq.prop)
                  .setAreaId(getReq.areaId)
                  .setStatus(VehiclePropStatus.UNAVAILABLE)
                  .build()
            }
          sendCarEventMessage(
            VehicleHalMessage.newBuilder().setMsgType(MsgType.GET_PROPERTY_RESP).setStatus(VhalStatus.RESULT_OK).addAllValue(values).build()
          )
        }
        MsgType.SET_PROPERTY_CMD -> {
          val updatedValues = mutableListOf<VehiclePropValue>()
          for (propValue in emulatorMsg.valueList) {
            val stored = if (propValue.hasStatus()) propValue else propValue.toBuilder().setStatus(VehiclePropStatus.AVAILABLE).build()
            vehicleProperties[stored.prop to stored.areaId] = stored
            updatedValues.add(stored)
          }
          sendCarEventMessage(VehicleHalMessage.newBuilder().setMsgType(MsgType.SET_PROPERTY_RESP).setStatus(VhalStatus.RESULT_OK).build())
          if (updatedValues.isNotEmpty()) {
            sendCarEventMessage(
              VehicleHalMessage.newBuilder()
                .setMsgType(MsgType.SET_PROPERTY_ASYNC)
                .setStatus(VhalStatus.RESULT_OK)
                .addAllValue(updatedValues)
                .build()
            )
            updatedValues.forEach(::sendVehicleEvent)
          }
        }
        else -> {}
      }
    }
  }

  private inner class VehicleService(private val executor: ExecutorService) : VehicleServiceGrpc.VehicleServiceImplBase() {

    override fun setVehicleProperty(request: VehicleServicePropValue, responseObserver: StreamObserver<Empty>) {
      executor.execute {
        updateVehicleProperty(request.toVhalPropValue())
        sendEmptyResponse(responseObserver)
      }
    }

    override fun getVehicleProperty(request: GetVehiclePropertyRequest, responseObserver: StreamObserver<VehicleServicePropValue>) {
      executor.execute {
        val address = request.address
        val propValue = vehicleProperties[address.propId to address.areaId]
        if (propValue == null) {
          responseObserver.onError(
            Status.NOT_FOUND.withDescription("Property ${address.propId} is not available for area ${address.areaId}").asRuntimeException()
          )
        } else {
          sendResponse(responseObserver, propValue.toVehicleServicePropValue())
        }
      }
    }

    override fun streamVehicleEvents(request: Empty, responseObserver: StreamObserver<VehicleEvent>) {
      val serverObserver = responseObserver as? ServerCallStreamObserver<VehicleEvent>
      serverObserver?.setOnCancelHandler {
        executor.execute {
          if (vehicleEventStreamObserver === responseObserver) {
            vehicleEventStreamObserver = null
          }
        }
      }
      executor.execute {
        if (serverObserver?.isCancelled != true) {
          vehicleEventStreamObserver = responseObserver
        }
      }
    }

    override fun listVehiclePropertyConfigs(
      request: ListVehiclePropertyConfigsRequest,
      responseObserver: StreamObserver<ListVehiclePropertyConfigsResponse>,
    ) {
      executor.execute {
        val requestedPropIds = request.propIdsList.toSet()
        val configs =
          vehicleProperties.keys
            .map { (propId, _) -> propId }
            .distinct()
            .filter { requestedPropIds.isEmpty() || it in requestedPropIds }
            .sorted()
            .map { propId ->
              VehicleServicePropConfig.newBuilder()
                .setProp(propId)
                .setAccess(VehicleServicePropConfig.Access.ACCESS_READ_WRITE)
                .setValueTypeValue(propId and 0x00ff0000)
                .build()
            }
        sendResponse(responseObserver, ListVehiclePropertyConfigsResponse.newBuilder().addAllConfigs(configs).build())
      }
    }

    override fun getAllVehicleProperties(
      request: GetAllVehiclePropertiesRequest,
      responseObserver: StreamObserver<GetAllVehiclePropertiesResponse>,
    ) {
      executor.execute {
        val requestedPropIds = request.propIdsList.toSet()
        val values =
          vehicleProperties.values
            .filter { requestedPropIds.isEmpty() || it.prop in requestedPropIds }
            .sortedWith(compareBy({ it.prop }, { it.areaId }))
            .map { it.toVehicleServicePropValue() }
        sendResponse(responseObserver, GetAllVehiclePropertiesResponse.newBuilder().addAllValues(values).build())
      }
    }

    override fun getVehiclePropertyMetadata(
      request: GetVehiclePropertyMetadataRequest,
      responseObserver: StreamObserver<GetVehiclePropertyMetadataResponse>,
    ) {
      executor.execute {
        val metadata = vehiclePropertyMetadata
        val requestedPropIds = request.propIdsList.toSet()
        val response =
          if (requestedPropIds.isEmpty()) {
            metadata
          } else {
            val properties = metadata.propertiesList.filter { it.prop in requestedPropIds }
            val enumNames = properties.flatMapTo(HashSet()) { it.dataEnumsList }
            metadata
              .toBuilder()
              .clearProperties()
              .addAllProperties(properties)
              .clearEnums()
              .addAllEnums(metadata.enumsList.filter { it.name in enumNames })
              .build()
          }
        sendResponse(responseObserver, response)
      }
    }

    override fun setVehicleProperties(
      request: SetVehiclePropertiesRequest,
      responseObserver: StreamObserver<SetVehiclePropertiesResponse>,
    ) {
      executor.execute {
        for (propValue in request.valuesList) {
          updateVehicleProperty(propValue.toVhalPropValue())
        }
        sendResponse(responseObserver, SetVehiclePropertiesResponse.newBuilder().setAppliedCount(request.valuesCount).build())
      }
    }

    override fun streamVehicleProperties(
      responseObserver: StreamObserver<SetVehiclePropertiesResponse>
    ): StreamObserver<VehicleServicePropValue> {
      val appliedCount = AtomicInteger()
      return object : EmptyStreamObserver<VehicleServicePropValue>() {
        override fun onNext(message: VehicleServicePropValue) {
          executor.execute {
            updateVehicleProperty(message.toVhalPropValue())
            appliedCount.incrementAndGet()
          }
        }

        override fun onCompleted() {
          executor.execute {
            sendResponse(responseObserver, SetVehiclePropertiesResponse.newBuilder().setAppliedCount(appliedCount.get()).build())
          }
        }
      }
    }
  }

  private inner class LoggingInterceptor : ServerInterceptor {

    override fun <ReqT, RespT> interceptCall(
      call: ServerCall<ReqT, RespT>,
      headers: Metadata,
      handler: ServerCallHandler<ReqT, RespT>,
    ): ServerCall.Listener<ReqT> {
      val methodName = call.methodDescriptor.fullMethodName
      val callRecord = GrpcCallRecord(methodName)
      grpcCallLog.add(callRecord)

      val forwardingCall =
        object : SimpleForwardingServerCall<ReqT, RespT>(call) {
          override fun sendMessage(response: RespT) {
            grpcSemaphore.withPermit {
              super.sendMessage(response)
              callRecord.responseMessageCounter.add(Unit)
            }
          }
        }
      return object : SimpleForwardingServerCallListener<ReqT>(handler.startCall(forwardingCall, headers)) {
        private var closedByHandler = false

        override fun onMessage(request: ReqT) {
          grpcSemaphore.withPermit {
            if (closedByHandler) {
              return
            }
            val status = grpcCallHandlers[methodName]?.invoke(request)
            if (status != null && !status.isOk) {
              closedByHandler = true
              callRecord.requestMessages.put(request as MessageOrBuilder)
              call.close(status, Metadata())
              return
            }
            super.onMessage(request)
            callRecord.requestMessages.put(request as MessageOrBuilder)
          }
        }

        override fun onHalfClose() {
          if (!closedByHandler) {
            super.onHalfClose()
          }
        }

        override fun onComplete() {
          if (!closedByHandler) {
            super.onComplete()
          }
          callRecord.completion.set(Unit)
        }

        override fun onCancel() {
          if (!closedByHandler) {
            super.onCancel()
          }
          callRecord.completion.cancel(false)
        }
      }
    }
  }

  class GrpcCallRecord(val methodName: String) {
    val request: MessageOrBuilder
      get() {
        while (true) {
          val request = requestMessages.poll(1, TimeUnit.SECONDS)
          if (request != null) {
            return request
          }
        }
      }

    val requestMessages = LinkedBlockingDeque<MessageOrBuilder>()

    /** One element is added to this queue for every response message sent to the client. */
    val responseMessageCounter = LinkedBlockingDeque<Unit>()

    /** Completed or canceled when the gRPC call is completed or canceled. */
    val completion: SettableFuture<Unit> = SettableFuture.create()

    fun waitForResponse(timeout: Duration) {
      responseMessageCounter.poll(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    }

    private fun waitForCompletion(timeout: Duration) {
      completion.get(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    }

    fun waitForCancellation(timeout: Duration) {
      try {
        waitForCompletion(timeout)
        fail("The $methodName call was not canceled")
      } catch (_: CancellationException) {
        // Expected.
      }
    }

    /**
     * Waits for the next gRPC request while dispatching UI events. Returns the next gRPC request and removes it from the queue of recorded
     * requests. Throws TimeoutException if the request does not arrive within the specified timeout.
     */
    @UiThread @Throws(TimeoutException::class) fun getNextRequest(timeout: Duration): MessageOrBuilder = requestMessages.get(timeout)

    override fun toString(): String {
      return requestMessages.firstOrNull()?.let { "$methodName(${shortDebugString(it)})" } ?: methodName
    }
  }

  class CallFilter(private vararg val methodNamesToIgnore: String) : Predicate<GrpcCallRecord> {
    override fun test(call: GrpcCallRecord): Boolean {
      return call.methodName !in methodNamesToIgnore
    }

    fun or(vararg moreMethodNamesToIgnore: String): CallFilter {
      return CallFilter(*arrayOf(*methodNamesToIgnore) + arrayOf(*moreMethodNamesToIgnore))
    }
  }

  class FakeDeviceHandle(private val emulator: FakeEmulator) : DeviceHandle {

    override val id: DeviceId
      get() = emulator.deviceId

    override val stateFlow: MutableStateFlow<DeviceState>

    override val scope = CoroutineScope(Dispatchers.Unconfined)

    init {
      val props =
        LocalEmulatorProperties.Builder()
          .apply {
            avdName = emulator.avdName
            avdPath = emulator.avdFolder
            displayName = emulator.avdName
            deviceType = emulator.deviceType
            icon = StudioIcons.DeviceExplorer.VIRTUAL_DEVICE_PHONE
          }
          .build()

      val state = DeviceState.Disconnected(props)
      stateFlow = MutableStateFlow(state)
    }

    fun setPair(pairedDeviceId: DeviceId?) {
      val props =
        state.properties
          .toBuilder()
          .apply {
            when (deviceType) {
              DeviceType.AI_GLASSES -> pairedPhoneId = pairedDeviceId
              else -> pairedGlassesInfos = pairedDeviceId?.let { listOf(PairedGlassesInfo(pairedDeviceId, null)) } ?: emptyList()
            }
          }
          .build()

      stateFlow.value = DeviceState.Disconnected(props)
    }
  }

  companion object {
    /** Creates a fake "Pixel 3 XL" AVD. The skin path in config.ini is absolute. */
    @JvmStatic
    fun createPhoneAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(29, 0),
    ): Path {
      val api = androidVersion.apiStringWithoutExtension
      val avdId = "Pixel_3_XL_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val skinFolder = getSkinFolder("pixel_3_xl")
      val systemImage = "system-images/android-$api/google_apis/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=800M
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=virtualscene
        hw.camera.front=emulated
        hw.cpu.arch=x86
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=Pixel 3 XL
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=Portrait
        hw.keyboard=yes
        hw.lcd.density=480
        hw.lcd.height=2960
        hw.lcd.width=1440
        hw.mainKeys=no
        hw.ramSize=1536
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        sdcard.size=512 MB
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name=${skinFolder.fileName}
        skin.path=${skinFolder}
        tag.display=Google APIs
        tag.id=google_apis
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density=480
        hw.lcd.height=2960
        hw.lcd.width=1440
        hw.ramSize = 1536
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.gyroscope = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Google APIs.
        Pkg.Revision=1
        SystemImage.Abi=x86_64
        SystemImage.TagId=google_apis
        SystemImage.TagDisplay=Google APIs
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake "Pixel 3 XL" AVD. The skin path in config.ini is absolute. */
    @JvmStatic
    fun createAvdWithSkinButtons(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(26, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Nexus_One_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val skinFolder = getSkinFolder("nexus_one")
      val systemImage = "system-images/android-$api/google_apis/x86/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=800M
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=virtualscene
        hw.camera.front=emulated
        hw.cpu.arch=x86
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=Nexus One
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=Portrait
        hw.keyboard=yes
        hw.lcd.density = 240
        hw.lcd.height = 800
        hw.lcd.width = 480
        hw.mainKeys=no
        hw.ramSize=512
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=yes
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        sdcard.size=512 MB
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name=${skinFolder.fileName}
        skin.path=${skinFolder}
        tag.display=Google APIs
        tag.id=google_apis
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch=x86
        hw.cpu.model=qemu32
        hw.cpu.ncore=4
        hw.lcd.density = 240
        hw.lcd.width = 480
        hw.lcd.height = 800
        hw.ramSize=1536
        hw.screen=multi-touch
        hw.dPad=false
        hw.rotaryInput=false
        hw.gsmModem=true
        hw.gps=true
        hw.battery=false
        hw.accelerometer=false
        hw.gyroscope=true
        hw.audioInput=true
        hw.audioOutput=true
        hw.sdCard=false
        android.sdk.root=$sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86 with Google APIs.
        Pkg.Revision=1
        SystemImage.Abi=x86
        SystemImage.TagId=google_apis
        SystemImage.TagDisplay=Google APIs
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake "Pixel Tablet" AVD. The skin path in config.ini is relative. */
    @JvmStatic
    fun createTabletAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(34, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Pixel_Tablet_API_$api"
      val avdFolder = parentFolder.resolve("$avdId.avd")
      val avdName = avdId.replace('_', ' ')
      val skinName = "pixel_tablet"
      val skinFolder = getSkinFolder(skinName)
      copyDirectory(skinFolder, sdkFolder.resolve("skins").resolve(skinName), false)
      val systemImage = "system-images/android-$api/google_apis_playstore/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6442450944
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=virtualscene
        hw.camera.front=emulated
        hw.cpu.arch=x86
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=pixel_tablet
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.lcd.density=320
        hw.lcd.height=1600
        hw.lcd.width=2560
        hw.mainKeys=no
        hw.ramSize=2048
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=no
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        sdcard.size=512M
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name=${skinName}
        skin.path=skins/${skinName}
        tag.display=Google Play
        tag.id=google_apis_playstore,tablet
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density=320
        hw.lcd.height=2560
        hw.lcd.width=1600
        hw.ramSize = 2048
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = true
        hw.accelerometer = false
        hw.gyroscope = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Google Play.
        Pkg.Revision=1
        SystemImage.Abi=x86_64
        SystemImage.TagId=google_apis_playstore
        SystemImage.TagDisplay=Google Play
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake "Pixel Fold" AVD. The skin path in config.ini is absolute. */
    @JvmStatic
    fun createFoldableAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(33, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Pixel_Fold_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val skinFolder = getSkinFolder("pixel_fold")
      val systemImage = "system-images/android-$api/google_apis_playstore/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=true
        abi.type=x86_64
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=800M
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=virtualscene
        hw.camera.front=emulated
        hw.cpu.arch=x86_64
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.manufacturer=Google
        hw.device.name=pixel_fold
        hw.displayRegion.0.1.height = 2092
        hw.displayRegion.0.1.width = 1080
        hw.displayRegion.0.1.xOffset = 0
        hw.displayRegion.0.1.yOffset = 0
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=Portrait
        hw.keyboard=yes
        hw.keyboard.lid=yes
        hw.lcd.density=420
        hw.lcd.height=1840
        hw.lcd.width=2208
        hw.mainKeys=no
        hw.ramSize=1536
        hw.sdCard=yes
        hw.sensor.hinge=yes
        hw.sensor.hinge.areas=1080-0-0-1840
        hw.sensor.hinge.count=1
        hw.sensor.hinge.defaults=180
        hw.sensor.hinge.ranges=0-180
        hw.sensor.hinge.sub_type=1
        hw.sensor.hinge.type=1
        hw.sensor.hinge_angles_posture_definitions=0-30, 30-150, 150-180
        hw.sensor.posture_list=1, 2, 3
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        sdcard.size=512M
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name=${skinFolder.fileName}
        skin.path=${skinFolder}
        tag.display=Google PLay
        tag.id=google_apis_playstore
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86_64
        hw.cpu.ncore = 4
        hw.lcd.width = 2208
        hw.lcd.height = 1840
        hw.lcd.depth = 16
        hw.lcd.circular = false
        hw.lcd.density = 420
        hw.displayRegion.0.1.xOffset = 0
        hw.displayRegion.0.1.yOffset = 0
        hw.displayRegion.0.1.width = 1080
        hw.displayRegion.0.1.height = 1840
        hw.ramSize = 1536
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.gyroscope = true
        hw.sensor.hinge = true
        hw.sensor.hinge.count = 1
        hw.sensor.hinge.type = 1
        hw.sensor.hinge.sub_type = 1
        hw.sensor.hinge.ranges = 0-180
        hw.sensor.hinge.defaults = 180
        hw.sensor.hinge.areas = 1080-0-0-1840
        hw.sensor.posture_list = 1, 2, 3
        hw.sensor.hinge_angles_posture_definitions = 0-30, 30-150, 150-180
        hw.sensor.hinge.fold_to_displayRegion.0.1_at_posture = 1
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Google APIs.
        Pkg.Revision=1
        SystemImage.Abi=x86_64
        SystemImage.TagId=google_apis
        SystemImage.TagDisplay=Google APIs
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake 7.4 "Rollable" AVD. */
    @JvmStatic
    fun createRollableAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(31, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "7.4_Rollable_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/google_apis/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=800M
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=virtualscene
        hw.camera.front=emulated
        hw.cpu.arch=x86_64
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name = 7.4in Rollable
        hw.displayRegion.0.1.height = 2428
        hw.displayRegion.0.1.width = 1080
        hw.displayRegion.0.1.xOffset = 0
        hw.displayRegion.0.1.yOffset = 0
        hw.displayRegion.0.2.height = 2428
        hw.displayRegion.0.2.width = 1366
        hw.displayRegion.0.2.xOffset = 0
        hw.displayRegion.0.2.yOffset = 0
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=Portrait
        hw.keyboard=yes
        hw.lcd.density = 420
        hw.lcd.height = 2428
        hw.lcd.width = 1600
        hw.mainKeys=no
        hw.ramSize=1536
        hw.sdCard=yes
        hw.sensor.hinge.type = 3
        hw.sensor.posture_list = 1, 2, 3
        hw.sensor.roll = yes
        hw.sensor.roll.count = 1
        hw.sensor.roll.defaults = 67.5
        hw.sensor.roll.direction = 1
        hw.sensor.roll.radius = 3
        hw.sensor.roll.ranges = 58.55-100
        hw.sensor.roll.resize_to_displayRegion.0.1_at_posture = 1
        hw.sensor.roll.resize_to_displayRegion.0.2_at_posture = 2
        hw.sensor.roll_percentages_posture_definitions = 58.55-76.45, 76.45-94.35, 94.35-100
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        sdcard.size=512 MB
        showDeviceFrame=no
        skin.dynamic=yes
        skin.name = 1600x2428
        skin.path = _no_skin
        tag.display=Google APIs
        tag.id=google_apis
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86_64
        hw.cpu.ncore = 4
        hw.lcd.width = 1600
        hw.lcd.height = 2428
        hw.lcd.density = 420
        hw.displayRegion.0.1.xOffset = 0
        hw.displayRegion.0.1.yOffset = 0
        hw.displayRegion.0.1.width = 1080
        hw.displayRegion.0.1.height = 2428
        hw.displayRegion.0.2.xOffset = 0
        hw.displayRegion.0.2.yOffset = 0
        hw.displayRegion.0.2.width = 1366
        hw.displayRegion.0.2.height = 2428
        hw.ramSize = 1536
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.gyroscope = true
        hw.sensor.hinge = true
        hw.sensor.hinge.count = 0
        hw.sensor.hinge.type = 3
        hw.sensor.hinge.sub_type = 0
        hw.sensor.posture_list = 1, 2, 3
        hw.sensor.hinge.fold_to_displayRegion.0.1_at_posture = 1
        hw.sensor.roll = true
        hw.sensor.roll.count = 1
        hw.sensor.roll.radius = 3
        hw.sensor.roll.ranges = 58.55-100
        hw.sensor.roll.direction = 1
        hw.sensor.roll.defaults = 67.5
        hw.sensor.roll_percentages_posture_definitions = 58.55-76.45, 76.45-94.35, 94.35-100
        hw.sensor.roll.resize_to_displayRegion.0.1_at_posture = 1
        hw.sensor.roll.resize_to_displayRegion.0.2_at_posture = 2
        hw.sensor.roll.resize_to_displayRegion.0.3_at_posture = 6
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Google APIs.
        Pkg.Revision=1
        SystemImage.Abi=x86_64
        SystemImage.TagId=google_apis
        SystemImage.TagDisplay=Google APIs
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake "Resizable" AVD. */
    @JvmStatic
    fun createResizableAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(32, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Resizable_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/google_apis/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86_64
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6442450944
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=virtualscene
        hw.camera.front=emulated
        hw.cpu.arch=x86_64
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name = resizable
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=Portrait
        hw.keyboard=yes
        hw.lcd.density = 420
        hw.lcd.height = 2340
        hw.lcd.width = 1080
        hw.mainKeys=no
        hw.ramSize=1536
        hw.resizable.configs = phone-0-1080-2340-420, foldable-1-1768-2208-420, tablet-2-1920-1200-240, desktop-3-1920-1080-160
        hw.sdCard=yes
        hw.sensor.hinge = yes
        hw.sensor.hinge.areas = 884-0-1-2208
        hw.sensor.hinge.count = 1
        hw.sensor.hinge.defaults = 180
        hw.sensor.hinge.ranges = 0-180
        hw.sensor.hinge.sub_type = 1
        hw.sensor.hinge.type = 1
        hw.sensor.hinge_angles_posture_definitions = 0-30, 30-150, 150-180
        hw.sensor.posture_list = 1, 2, 3
        hw.sensors.orientation=yes
        hw.sensors.proximity=no
        hw.trackBall=no
        image.sysdir.1 = $systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        sdcard.size=512M
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name=1080x2340
        skin.path=_no_skin
        tag.display=Google APIs
        tag.id=google_apis
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86_64
        hw.cpu.ncore = 4
        hw.lcd.width = 1080
        hw.lcd.height = 2340
        hw.lcd.density = 420
        hw.ramSize = 1536
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = true
        hw.accelerometer = false
        hw.gyroscope = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sensor.hinge.resizable.config = 1
        hw.sdCard = true
        hw.sdCard.path = ${avdFolder}/sdcard.img
        android.sdk.root = $sdkFolder
        hw.initialOrientation = Portrait
        hw.device.name = resizable
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Google APIs.
        Pkg.Revision=1
        SystemImage.Abi=x86_64
        SystemImage.TagId=google_apis
        SystemImage.TagDisplay=Google APIs
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake "Android Wear Round" AVD. The skin path in config.ini is absolute. */
    @JvmStatic
    fun createWatchAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(33, 0),
      skinFolder: Path? = getSkinFolder("wearos_small_round"),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Android_Wear_Round_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-wear/x86/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=true
        abi.type=x86
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=2G
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=None
        hw.camera.front=None
        hw.cpu.arch=x86
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=wear_round
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=Portrait
        hw.keyboard=yes
        hw.keyboard.lid=yes
        hw.lcd.density=240
        hw.lcd.height=320
        hw.lcd.width=320
        hw.mainKeys=yes
        hw.ramSize=512
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.size=512M
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name=${skinFolder?.fileName ?: "no skin"}
        skin.path=${skinFolder ?: "_no_skin"}
        tag.display=Wear OS
        tag.id=android-wear
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density=240
        hw.lcd.height=320
        hw.lcd.width=320
        hw.ramSize = 1536
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.gyroscope = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = true
        hw.sdCard.path = $avdFolder/sdcard.img
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=Android SDK Platform
        Pkg.UserSrc=false
        Pkg.Revision=8
        SystemImage.Abi=x86
        SystemImage.GpuSupport=true
        SystemImage.TagId=android-wear
        SystemImage.TagDisplay=Wear OS
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake XR Headset AVD. */
    @JvmStatic
    fun createXrHeadsetAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(34, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "XR_Headset"
      val abi = "x86_64"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-xr/$abi/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=true
        abi.type=$abi
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6G
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=None
        hw.camera.front=None
        hw.cpu.arch=$abi
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=xr_headset_device
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.keyboard.lid=yes
        hw.lcd.density = 320
        hw.lcd.height=2558
        hw.lcd.width=2560
        hw.mainKeys = no
        hw.ramSize = 4096
        hw.screen=no-touch
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=yes
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.size=512M
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name = 2560x2368
        skin.path = _no_skin
        tag.displaynames = Android XR System Image
        tag.ids=android-xr
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = $abi
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density=320
        hw.lcd.width=2560
        hw.lcd.height=2368
        hw.initialOrientation = landscape
        hw.ramSize = 4096
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.gyroscope = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = true
        hw.sdCard.path = $avdFolder/sdcard.img
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
          Pkg.Desc=Android XR SDK System Image $abi
          Pkg.UserSrc=false
          Pkg.Revision=2
          SystemImage.Abi=$abi
          SystemImage.GpuSupport=true
          SystemImage.TagId=android-xr
          SystemImage.TagDisplay=Android XR System Image
          """
          .trimIndent()

      val advancedFeatures = "XrHandAndEyePointers = on\n"

      createSystemImage(systemImageFolder, androidVersion, sourceProperties, advancedFeatures)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake XR Glasses AVD. */
    @JvmStatic
    fun createXrGlassesAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(34, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "XR_Glasses"
      val abi = "x86_64"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-xr/$abi/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=true
        abi.type=$abi
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6G
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=None
        hw.camera.front=None
        hw.cpu.arch=$abi
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=xr_glasses_device
        hw.dimmingLevels=0.0,0.25,0.5,0.75,1.0
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.keyboard.lid=yes
        hw.lcd.density = 320
        hw.lcd.width = 1920
        hw.lcd.height = 1200
        hw.mainKeys = no
        hw.ramSize = 4096
        hw.screen=no-touch
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=yes
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.size=512M
        showDeviceFrame=yes
        skin.dynamic=yes
        skin.name = 1920x1200
        skin.path = _no_skin
        tag.displaynames = Android XR System Image
        tag.ids=android-xr
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = $abi
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density=320
        hw.lcd.width=1920
        hw.lcd.height=1200
        hw.initialOrientation = landscape
        hw.ramSize = 4096
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.gyroscope = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = true
        hw.sdCard.path = $avdFolder/sdcard.img
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=Android XR SDK System Image $abi
        Pkg.UserSrc=false
        Pkg.Revision=2
        SystemImage.Abi=$abi
        SystemImage.GpuSupport=true
        SystemImage.TagId=android-xr
        SystemImage.TagDisplay=Android XR System Image
        """
          .trimIndent()

      val advancedFeatures =
        """
        XrDimming = on
        XrHandAndEyePointers = on
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties, advancedFeatures)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake Audio Glasses AVD. */
    @JvmStatic
    fun createAudioGlassesAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(34, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Audio_Glasses"
      val abi = "x86_64"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-xr-glasses/$abi/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=$abi
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6G
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=None
        hw.camera.front=emulated
        hw.cpu.arch=$abi
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=ai_glasses_device
        hw.gps=no
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.keyboard.lid=yes
        hw.lcd.transparent=yes
        environment.width=1200
        environment.height=900
        hw.mainKeys=no
        hw.ramSize=3096
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.size=512M
        showDeviceFrame=yes
        tag.displaynames=Intelligent Eyewear
        tag.ids=ai-glasses
        hw.touchpad0=true
        hw.touchpad0.width=1543
        hw.touchpad0.height=297
        hw.screen=no-touch
        hw.ledIndicators=yes
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch=$abi
        hw.cpu.model=qemu32
        hw.cpu.ncore=4
        hw.lcd.density=160
        hw.lcd.width=450
        hw.lcd.height=450
        hw.initialOrientation=portrait
        hw.ramSize=3072
        hw.screen=multi-touch
        hw.dPad=false
        hw.rotaryInput=false
        hw.gsmModem=true
        hw.gps=false
        hw.battery=true
        hw.accelerometer=false
        hw.gyroscope=true
        hw.audioInput=true
        hw.audioOutput=true
        hw.sdCard=true
        hw.sdCard.path=$avdFolder/sdcard.img
        hw.touchpad0=true
        hw.touchpad0.width=1543
        hw.touchpad0.height=297
        android.sdk.root=$sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=Android XR Glasses SDK System Image
        Pkg.UserSrc=false
        Pkg.Revision=2
        SystemImage.Abi=$abi
        SystemImage.GpuSupport=true
        SystemImage.TagId=android-xr-glasses
        SystemImage.TagDisplay=Android XR Glasses
        """
          .trimIndent()

      val advancedFeatures = "XrStatusLed = on\n"

      createSystemImage(systemImageFolder, androidVersion, sourceProperties, advancedFeatures)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake Display Glasses AVD. */
    @JvmStatic
    fun createDisplayGlassesAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(34, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Display_Glasses"
      val abi = "x86_64"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-xr-glasses/$abi/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=$abi
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6G
        hw.accelerometer=yes
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=None
        hw.camera.front=emulated
        hw.cpu.arch=$abi
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.name=ai_glasses_device
        hw.gps=no
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.keyboard.lid=yes
        hw.lcd.density=160
        hw.lcd.width=450
        hw.lcd.height=450
        hw.lcd.transparent=yes
        environment.width=1200
        environment.height=900
        hw.mainKeys=no
        hw.ramSize=3096
        hw.sdCard=yes
        hw.sensors.orientation=yes
        hw.sensors.proximity=yes
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.size=512M
        showDeviceFrame=yes
        tag.displaynames=Intelligent Eyewear
        tag.ids=ai-glasses
        hw.touchpad0=true
        hw.touchpad0.width=1543
        hw.touchpad0.height=297
        hw.screen=no-touch
        hw.ledIndicators=yes
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch=$abi
        hw.cpu.model=qemu32
        hw.cpu.ncore=4
        hw.lcd.density=160
        hw.lcd.width=450
        hw.lcd.height=450
        hw.initialOrientation=portrait
        hw.ramSize=3072
        hw.screen=multi-touch
        hw.dPad=false
        hw.rotaryInput=false
        hw.gsmModem=true
        hw.gps=false
        hw.battery=true
        hw.accelerometer=false
        hw.gyroscope=true
        hw.audioInput=true
        hw.audioOutput=true
        hw.sdCard=true
        hw.sdCard.path=$avdFolder/sdcard.img
        hw.touchpad0=true
        hw.touchpad0.width=1543
        hw.touchpad0.height=297
        android.sdk.root=$sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=Android XR Glasses SDK System Image
        Pkg.UserSrc=false
        Pkg.Revision=2
        SystemImage.Abi=$abi
        SystemImage.GpuSupport=true
        SystemImage.TagId=android-xr-glasses
        SystemImage.TagDisplay=Android XR Glasses
        """
          .trimIndent()

      val advancedFeatures = "XrStatusLed = on\n"

      createSystemImage(systemImageFolder, androidVersion, sourceProperties, advancedFeatures)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake Automotive AVD. */
    @JvmStatic
    fun createAutomotiveAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(32, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Automotive_1024p_landscape_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-automotive-playstore/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86_64
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=6442450944
        hw.accelerometer=no
        hw.arc=false
        hw.audioInput=yes
        hw.battery=no
        hw.camera.back=None
        hw.camera.front=None
        hw.cpu.arch=x86_64
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.manufacturer = Google
        hw.device.name=automotive_1024p_landscape
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.lcd.density = 160
        hw.lcd.height = 768
        hw.lcd.width = 1024
        hw.mainKeys=no
        hw.ramSize=2048
        hw.sdCard=yes
        hw.sensors.orientation=no
        hw.sensors.proximity=no
        hw.trackBall=no
        hw.display6.width=400
        hw.display6.height=600
        hw.display6.density=120
        hw.display6.flag=0
        hw.display7.width=3000
        hw.display7.height=600
        hw.display7.density=120
        hw.display7.flag=0
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        sdcard.path=${avdFolder}/sdcard.img
        showDeviceFrame=no
        skin.dynamic=yes
        skin.path=_no_skin
        tag.display = Automotive with Play Store
        tag.id = android-automotive-playstore
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86_64
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density = 160
        hw.lcd.width = 1024
        hw.lcd.height = 768
        hw.ramSize = 2048
        hw.multi_display_window = false
        hw.hotplug_multi_display = false
        hw.screen = multi-touch
        hw.display6.width=400
        hw.display6.height=600
        hw.display6.density=120
        hw.display6.flag=0
        hw.display7.width=3000
        hw.display7.height=600
        hw.display7.density=120
        hw.display7.flag=0
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = true
        hw.gps = true
        hw.battery = false
        hw.accelerometer = false
        hw.sensors.gyroscope_uncalibrated = true
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Google Play Store.
        SystemImage.Abi=x86_64
        SystemImage.TagId=android-automotive-playstore
        SystemImage.TagDisplay=Automotive with Play Store
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake TV AVD. */
    @JvmStatic
    fun createTvAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(30, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Android_TV_1080p_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-tv/x86/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=2G
        hw.accelerometer=no
        hw.arc=false
        hw.audioInput=yes
        hw.battery=no
        hw.camera.back=None
        hw.camera.front=None
        hw.cpu.arch=x86
        hw.cpu.ncore=4
        hw.dPad=yes
        hw.device.manufacturer=Google
        hw.device.name=tv_1080p
        hw.gps=no
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.lcd.density=320
        hw.lcd.height=1080
        hw.lcd.width=1920
        hw.mainKeys=no
        hw.ramSize=1536
        hw.sdCard=no
        hw.sensors.orientation=no
        hw.sensors.proximity=no
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        showDeviceFrame=no
        skin.dynamic=yes
        skin.path=_no_skin
        tag.display=Android TV
        tag.id=android-tv
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density = 320
        hw.lcd.width = 1920
        hw.lcd.height = 1080
        hw.ramSize = 1536
        hw.screen = no-touch
        hw.dPad = true
        hw.rotaryInput = false
        hw.gsmModem = false
        hw.gps = false
        hw.battery = false
        hw.accelerometer = false
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86 with Android TV.
        SystemImage.Abi=x86
        SystemImage.TagId=android-tv
        SystemImage.TagDisplay=Android TV
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    /** Creates a fake Desktop AVD. */
    @JvmStatic
    fun createDesktopAvd(
      parentFolder: Path,
      sdkFolder: Path = getSdkFolder(parentFolder),
      androidVersion: AndroidVersion = AndroidVersion(37, 0),
    ): Path {
      val api = androidVersion.androidApiLevel.majorVersion
      val avdId = "Desktop_API_$api"
      val avdFolder = parentFolder.resolve("${avdId}.avd")
      val avdName = avdId.replace('_', ' ')
      val systemImage = "system-images/android-$api/android-desktop/x86_64/"
      val systemImageFolder = sdkFolder.resolve(systemImage)

      val configIni =
        """
        AvdId=${avdId}
        PlayStore.enabled=false
        abi.type=x86_64
        avd.ini.displayname=${avdName}
        avd.ini.encoding=UTF-8
        disk.dataPartition.size=2G
        hw.accelerometer=no
        hw.arc=false
        hw.audioInput=yes
        hw.battery=yes
        hw.camera.back=None
        hw.camera.front=None
        hw.cpu.arch=x86_64
        hw.cpu.ncore=4
        hw.dPad=no
        hw.device.manufacturer=Google
        hw.device.name=desktop_small
        hw.gps=yes
        hw.gpu.enabled=yes
        hw.gpu.mode=auto
        hw.initialOrientation=landscape
        hw.keyboard=yes
        hw.lcd.density=160
        hw.lcd.height=1080
        hw.lcd.width=1920
        hw.mainKeys=no
        hw.ramSize=2048
        hw.sdCard=no
        hw.sensors.orientation=no
        hw.sensors.proximity=no
        hw.trackBall=no
        image.sysdir.1=$systemImage
        runtime.network.latency=none
        runtime.network.speed=full
        showDeviceFrame=no
        skin.dynamic=yes
        skin.path=_no_skin
        tag.display=Android Desktop
        tag.id=android-desktop
        """
          .trimIndent()

      val hardwareIni =
        """
        hw.cpu.arch = x86_64
        hw.cpu.model = qemu32
        hw.cpu.ncore = 4
        hw.lcd.density = 160
        hw.lcd.width = 1920
        hw.lcd.height = 1080
        hw.ramSize = 2048
        hw.screen = multi-touch
        hw.dPad = false
        hw.rotaryInput = false
        hw.gsmModem = false
        hw.gps = true
        hw.battery = true
        hw.accelerometer = false
        hw.audioInput = true
        hw.audioOutput = true
        hw.sdCard = false
        android.sdk.root = $sdkFolder
        """
          .trimIndent()

      val sourceProperties =
        """
        Pkg.Desc=System Image x86_64 with Android Desktop.
        SystemImage.Abi=x86_64
        SystemImage.TagId=android-desktop
        SystemImage.TagDisplay=Android Desktop
        SystemImage.GpuSupport=true
        Addon.VendorId=google
        Addon.VendorDisplay=Google Inc.
        """
          .trimIndent()

      createSystemImage(systemImageFolder, androidVersion, sourceProperties)
      return createAvd(avdId, avdFolder, configIni, hardwareIni)
    }

    private fun createSystemImage(
      systemImageFolder: Path,
      androidVersion: AndroidVersion,
      sourceProperties: String,
      advancedFeatures: String? = null,
    ) {
      if (Files.exists(systemImageFolder.resolve(SystemImageManager.SYS_IMG_NAME))) {
        return
      }
      systemImageFolder.createDirectories()
      val abi = systemImageFolder.fileName.toString()
      val packageContents =
        """
          <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
          <ns:sdk-sys-img xmlns:ns="http://schemas.android.com/sdk/android/repo/sys-img2/04">
            <localPackage path="${systemImageFolder.toString().replace('/', ';')}" obsolete="false">
              <type-details xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="ns:sysImgDetailsType">
                <api-level>${androidVersion.androidApiLevel}</api-level>
                <tag><id>google_apis</id><display>Google APIs</display></tag>
                <vendor><id>google</id><display>Google Inc.</display></vendor>
                <abis>$abi</abis>
              </type-details>
              <revision><major>9</major></revision>
              <display-name>Google APIs System Image</display-name>
            </localPackage>
          </ns:sdk-sys-img>
          """
          .trimIndent()
      Files.writeString(systemImageFolder.resolve("package.xml"), packageContents)
      Files.writeString(systemImageFolder.resolve("source.properties"), sourceProperties + '\n' + androidVersion.sourceProperties)
      if (advancedFeatures != null) {
        Files.writeString(systemImageFolder.resolve("advancedFeatures.ini"), advancedFeatures)
      }
      Files.createFile(systemImageFolder.resolve(SystemImageManager.SYS_IMG_NAME))
    }

    private val deviceManager: DeviceManager by lazy {
      val log = NullLogger.getLogger()
      DeviceManager(
        mapOf(
          DeviceCategory.VENDOR to DeviceResourceTable(log, { true }, DeviceManager.VENDOR_DEVICE_RESOURCES),
          DeviceCategory.DEFAULT to DeviceResourceTable(log, { true }, listOf("devices")),
        )
      )
    }

    @JvmStatic
    private fun createAvd(avdId: String, avdFolder: Path, configIni: String, hardwareIni: String): Path {
      avdFolder.createDirectories()
      val configIniFile = avdFolder.resolve("config.ini")
      Files.writeString(configIniFile, configIni)
      addDeviceHash(configIniFile)
      Files.writeString(avdFolder.resolve("hardware-qemu.ini"), hardwareIni)
      writeKeyValueFile(avdFolder.parent.resolve("$avdId.ini"), mapOf("path" to avdFolder.toString()))
      return avdFolder
    }

    /**
     * Adds [ConfigKey.DEVICE_HASH_V2] matching the built-in device profile if not already present so that background `AvdManager` scans do
     * not rewrite `config.ini` in place via `updateDeviceChanged`.
     */
    private fun addDeviceHash(configIniFile: Path) {
      val keys = setOf(ConfigKey.DEVICE_HASH_V2, ConfigKey.DEVICE_NAME, ConfigKey.DEVICE_MANUFACTURER)
      val props = readKeyValueFile(configIniFile, keys)
      if (ConfigKey.DEVICE_HASH_V2 in props) return
      val deviceName = props[ConfigKey.DEVICE_NAME] ?: return
      val deviceManufacturer = props[ConfigKey.DEVICE_MANUFACTURER] ?: return
      val device = deviceManager.getDevice(deviceName, deviceManufacturer) ?: return
      val hash = HardwareProperties.getHardwareProperties(device)[ConfigKey.DEVICE_HASH_V2] ?: return
      updateKeyValueFile(configIniFile, mapOf(ConfigKey.DEVICE_HASH_V2 to hash))
    }

    @JvmStatic fun getSkinFolder(skinName: String): Path = getDeviceArtFolder().resolve(skinName)

    @JvmStatic fun getDeviceArtFolder(): Path = TestUtils.resolveWorkspacePathUnchecked(DEVICE_ART_RESOURCES_DIR)

    @JvmStatic fun grpcServerName(port: Int) = "FakeEmulator@${port}"

    @JvmStatic fun getSdkFolder(avdRootFolder: Path): Path = avdRootFolder.resolve("Sdk")

    /**
     * Waits for the next queued item while dispatching UI events. Returns the next item and removes it from the queue of recorded items.
     * Throws TimeoutException if the specified waiting time elapses before an element is available.
     */
    @UiThread
    @Throws(TimeoutException::class)
    private fun <T : Any> LinkedBlockingDeque<T>.get(timeout: Duration, filter: Predicate<T> = alwaysTrue()): T {
      val timeoutMillis = timeout.inWholeMilliseconds
      val deadline = System.currentTimeMillis() + timeoutMillis
      var waitUnit = ((timeoutMillis + 9) / 10).coerceAtMost(10)
      while (waitUnit > 0) {
        UIUtil.dispatchAllInvocationEvents()
        val call = poll(waitUnit, TimeUnit.MILLISECONDS)
        if (call != null && filter.test(call)) {
          return call
        }
        waitUnit = waitUnit.coerceAtMost(deadline - System.currentTimeMillis())
      }
      throw TimeoutException()
    }

    @JvmStatic
    val DEFAULT_CALL_FILTER =
      CallFilter(
        "android.emulation.control.EmulatorController/getVmState",
        "android.emulation.control.EmulatorController/getDisplayConfigurations",
        "android.emulation.control.EmulatorController/streamNotification",
        "android.emulation.control.EmulatorController/getXrOptions",
        "android.emulation.control.EmulatorController/getHostCameras",
        "android.emulation.control.EmulatorController/getEnvironment",
        "android.emulation.control.EmulatorController/streamAnimationState",
      )
    val IGNORE_SCREENSHOT_CALL_FILTER = DEFAULT_CALL_FILTER.or("android.emulation.control.EmulatorController/streamScreenshot")

    private fun createDefaultVehicleProperties(): Map<Pair<Int, Int>, VehiclePropValue> {
      fun int32Prop(propId: Int, vararg values: Int, areaId: Int = 0): Pair<Pair<Int, Int>, VehiclePropValue> {
        val prop =
          VehiclePropValue.newBuilder()
            .setProp(propId)
            .setAreaId(areaId)
            .setStatus(VehiclePropStatus.AVAILABLE)
            .apply { values.forEach(::addInt32Values) }
            .build()
        return (propId to areaId) to prop
      }

      fun int64Prop(propId: Int, vararg values: Long, areaId: Int = 0): Pair<Pair<Int, Int>, VehiclePropValue> {
        val prop =
          VehiclePropValue.newBuilder()
            .setProp(propId)
            .setAreaId(areaId)
            .setStatus(VehiclePropStatus.AVAILABLE)
            .apply { values.forEach(::addInt64Values) }
            .build()
        return (propId to areaId) to prop
      }

      fun floatProp(propId: Int, vararg values: Float, areaId: Int = 0): Pair<Pair<Int, Int>, VehiclePropValue> {
        val prop =
          VehiclePropValue.newBuilder()
            .setProp(propId)
            .setAreaId(areaId)
            .setStatus(VehiclePropStatus.AVAILABLE)
            .apply { values.forEach(::addFloatValues) }
            .build()
        return (propId to areaId) to prop
      }

      fun stringProp(propId: Int, value: String, areaId: Int = 0): Pair<Pair<Int, Int>, VehiclePropValue> {
        val prop =
          VehiclePropValue.newBuilder()
            .setProp(propId)
            .setAreaId(areaId)
            .setStatus(VehiclePropStatus.AVAILABLE)
            .setStringValue(value)
            .build()
        return (propId to areaId) to prop
      }

      return mapOf(
        floatProp(291504647, 0f), // PERF_VEHICLE_SPEED
        floatProp(291504648, 0f), // PERF_VEHICLE_SPEED_DISPLAY
        int32Prop(289408000, 4), // GEAR_SELECTION = GEAR_PARK
        int32Prop(289408009, 1), // IGNITION_STATE = LOCK
        int32Prop(287310850, 1), // PARKING_BRAKE_ON = true
        int32Prop(287310855, 0), // NIGHT_MODE = false
        int32Prop(287310853, 0), // FUEL_LEVEL_LOW = false
        stringProp(286261505, "Android"), // INFO_MAKE
        int32Prop(289407235, 2026), // INFO_MODEL_YEAR
        int32Prop(289472773, 1, 10), // INFO_FUEL_TYPE = [UNLEADED, ELECTRIC]
        int32Prop(289407747, 2), // ENGINE_OIL_LEVEL = NORMAL
        floatProp(291505923, 21.5f), // ENV_OUTSIDE_TEMPERATURE
        int64Prop(290459443, 1000L), // VHAL_HEARTBEAT
        floatProp(358614275, 20.0f, areaId = 0x1), // HVAC_TEMPERATURE_SET (Row 1 L)
        floatProp(358614275, 22.0f, areaId = 0x4), // HVAC_TEMPERATURE_SET (Row 1 R)
        int32Prop(371198722, 1, areaId = 0x1), // DOOR_LOCK (Row 1 L) = true
        int64Prop(290521862, 1L, 100L, 100L, 100L, 100L), // WHEEL_TICK
      )
    }
  }
}

/**
 * Computes size of the largest rectangle with aspect ratio determined by [width] and [height] rotated by [rotation] quadrants that fits
 * into [maxWidth] by [maxHeight] rectangle and also doesn't exceed [width] by [height].
 */
private fun computeConstrainedSize(width: Int, height: Int, rotation: Int, maxWidth: Int, maxHeight: Int): Dimension {
  val aspectRatio = height.toDouble() / width
  val w = if (maxWidth == 0) width else min(maxWidth, width)
  val h = if (maxHeight == 0) height else min(maxHeight, height)
  return when (rotation % 2) {
    0 -> Dimension(w.coerceAtMost(h.scaled(1 / aspectRatio)), h.coerceAtMost(w.scaled(aspectRatio)))
    else -> Dimension(h.coerceAtMost(w.scaled(1 / aspectRatio)), w.coerceAtMost(h.scaled(aspectRatio)))
  }
}

private val AndroidVersion.sourceProperties: String
  get() {
    val result = StringBuilder()
    result.append("AndroidVersion.ApiLevel=${androidApiLevel.majorVersion}\n")
    if (codename != null) {
      result.append("AndroidVersion.CodeName=$codename\n")
    }
    if (extensionLevel != null) {
      result.append("AndroidVersion.ExtensionLevel=$extensionLevel\n")
    }
    result.append("AndroidVersion.IsBaseSdk=$isBaseExtension")
    return result.toString()
  }

private class ColorScheme(val start1: Color, val end1: Color, val start2: Color, val end2: Color)

private val COLOR_SCHEMES =
  listOf(
    ColorScheme(Color(236, 112, 99), Color(250, 219, 216), Color(212, 230, 241), Color(84, 153, 199)),
    ColorScheme(Color(154, 236, 99), Color(230, 250, 216), Color(238, 212, 241), Color(188, 84, 199)),
    ColorScheme(Color(99, 222, 236), Color(216, 247, 250), Color(241, 223, 212), Color(199, 130, 84)),
    ColorScheme(Color(181, 99, 236), Color(236, 216, 250), Color(215, 241, 212), Color(95, 199, 84)),
  )

private const val DEVICE_ART_RESOURCES_DIR = "tools/adt/idea/artwork/resources/device-art-resources"

/** Converts a property value used by `CarService` to its `VehicleService` equivalent. */
private fun VehiclePropValue.toVehicleServicePropValue(): VehicleServicePropValue {
  val builder =
    VehicleServicePropValue.newBuilder()
      .setProp(prop)
      .setAreaId(areaId)
      .setTimestamp(timestamp)
      .setStatus(
        when (status) {
          VehiclePropStatus.AVAILABLE -> VehicleServicePropValue.Status.AVAILABLE
          VehiclePropStatus.ERROR -> VehicleServicePropValue.Status.ERROR
          else -> VehicleServicePropValue.Status.NOT_AVAILABLE_GENERAL
        }
      )
      .addAllInt32Values(int32ValuesList)
      .addAllInt64Values(int64ValuesList)
      .addAllFloatValues(floatValuesList)
      .setByteValues(bytesValue)
      .setStringValue(stringValue)
  return builder.build()
}

/** Converts a property value used by `VehicleService` to its `CarService` equivalent. */
private fun VehicleServicePropValue.toVhalPropValue(): VehiclePropValue {
  val builder =
    VehiclePropValue.newBuilder()
      .setProp(prop)
      .setAreaId(areaId)
      .setStatus(
        when (status) {
          VehicleServicePropValue.Status.AVAILABLE -> VehiclePropStatus.AVAILABLE
          VehicleServicePropValue.Status.ERROR -> VehiclePropStatus.ERROR
          else -> VehiclePropStatus.UNAVAILABLE
        }
      )
      .addAllInt32Values(int32ValuesList)
      .addAllInt64Values(int64ValuesList)
      .addAllFloatValues(floatValuesList)
  if (timestamp != 0L) {
    builder.setTimestamp(timestamp)
  }
  if (!byteValues.isEmpty) {
    builder.setBytesValue(byteValues)
  }
  if (stringValue.isNotEmpty()) {
    builder.setStringValue(stringValue)
  }
  return builder.build()
}
