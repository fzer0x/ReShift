package ox.fzer0x.snakeloader.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferManager
import ox.fzer0x.snakeloader.CodeShareApiService
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.GitHubApiService
import ox.fzer0x.snakeloader.RpcBridge
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.SettingsManager
import ox.fzer0x.snakeloader.ZygiskManager
import ox.fzer0x.snakeloader.UpdateManager
import ox.fzer0x.snakeloader.data.NativeMemoryScanner
import ox.fzer0x.snakeloader.data.PatchRepository
import ox.fzer0x.snakeloader.data.PatchTransactionManager
import ox.fzer0x.snakeloader.ui.screens.*
import ox.fzer0x.snakeloader.ui.viewmodels.AppsViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.StatusViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.ProcessViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.ShellViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.MemoryInspectorViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.AdvancedFridaViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.SettingsViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.AppDetailsViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.DexDecompilerViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.DeviceSpooferViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.FridaPatcherViewModel

sealed class Screen(val route: String) {
    object Status : Screen("status")
    object Modules : Screen("modules")
    object Apps : Screen("apps")
    object Logs : Screen("logs")
    object Settings : Screen("settings")
    object FridaToolbox : Screen("frida_toolbox")
    object RepoBrowser : Screen("repo_browser")
    object CodeShareBrowser : Screen("codeshare_browser")
    object AssetBrowser : Screen("asset_browser")
    object ZygiskSettings : Screen("zygisk_settings")
    object StalkerToolbox : Screen("stalker_toolbox")
    object MemoryInspector : Screen("memory_inspector")
    object Il2CppInspector : Screen("il2cpp_inspector")
    object DexDecompiler : Screen("dex_decompiler")
    object DeviceSpoofer : Screen("device_spoofer")
    object FridaPatcher : Screen("frida_patcher")
    object AdvancedFrida : Screen("advanced_frida/{packageName}") {
        fun createRoute(packageName: String) = "advanced_frida/${Uri.encode(packageName)}"
    }
    object ScriptEditor : Screen("script_editor/{scriptId}") {
        fun createRoute(scriptId: String) = "script_editor/${Uri.encode(scriptId)}"
    }
    object AppDetails : Screen("app_details/{packageName}") {
        fun createRoute(packageName: String) = "app_details/${Uri.encode(packageName)}"
    }
    object ModuleDetails : Screen("module_details/{scriptId}") {
        fun createRoute(scriptId: String) = "module_details/${Uri.encode(scriptId)}"
    }
}

@Composable
fun ReShiftNavGraph(
    navController: NavHostController,
    fridaManager: FridaManager,
    githubApiService: GitHubApiService,
    codeShareApiService: CodeShareApiService,
    scriptManager: ScriptManager,
    settingsManager: SettingsManager,
    zygiskManager: ZygiskManager,
    updateManager: UpdateManager,
    statusViewModel: StatusViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return StatusViewModel(fridaManager, scriptManager, settingsManager) as T
            }
        }
    ),
    modifier: Modifier = Modifier
) {
    val appsViewModel: AppsViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AppsViewModel(scriptManager) as T
            }
        }
    )

    val settingsViewModel: SettingsViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(fridaManager, settingsManager, updateManager) as T
            }
        }
    )

    val processViewModel: ProcessViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ProcessViewModel(fridaManager) as T
            }
        }
    )

    val shellViewModel: ShellViewModel = viewModel()

    val rpcBridge: RpcBridge = koinInject()
    val patchRepository: PatchRepository = koinInject()
    val patchTransactionManager: PatchTransactionManager = koinInject()
    val nativeMemoryScanner: NativeMemoryScanner = koinInject()

    val memoryInspectorViewModel: MemoryInspectorViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val viewModel = MemoryInspectorViewModel(
                    rpcBridge = rpcBridge,
                    fridaManager = fridaManager,
                    patchRepository = patchRepository,
                    transactionManager = patchTransactionManager,
                    nativeMemoryScanner = nativeMemoryScanner
                )
                fridaManager.getDetectedHooks().forEach { hookName ->
                    viewModel.addDetectedHook(hookName)
                }
                return viewModel as T
            }
        }
    )

    val deviceSpooferManager: DeviceSpooferManager = koinInject()

    val advancedFridaViewModel: AdvancedFridaViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val viewModel = AdvancedFridaViewModel(settingsManager, deviceSpooferManager)
                viewModel.setSelectedFridaBinary(fridaManager.selectedFridaBinary)
                return viewModel as T
            }
        }
    )

    val il2cppViewModel: Il2CppViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return Il2CppViewModel(fridaManager, scriptManager, deviceSpooferManager) as T
            }
        }
    )

    val dexDecompilerViewModel: DexDecompilerViewModel = koinViewModel()

    NavHost(
        navController = navController,
        startDestination = Screen.Status.route,
        modifier = modifier
    ) {
        composable(Screen.Status.route) {
            StatusScreen(
                viewModel = statusViewModel,
                scriptManager = scriptManager,
                fridaManager = fridaManager,
                onNavigateToToolbox = {
                    navController.navigate(Screen.FridaToolbox.route)
                },
                onNavigateToSettings = {
                    navController.navigate(Screen.Settings.route)
                },
                onNavigateToStalker = {
                    navController.navigate(Screen.StalkerToolbox.route)
                },
                onNavigateToIl2CppInspector = { engine ->
                    il2cppViewModel.setDumperEngine(engine)
                    navController.navigate(Screen.Il2CppInspector.route)
                },
                onNavigateToDeviceSpoofer = {
                    navController.navigate(Screen.DeviceSpoofer.route)
                },
                onNavigateToMemoryInspector = {
                    navController.navigate(Screen.MemoryInspector.route)
                }
            )
        }
        composable(Screen.Modules.route) {
            ModulesScreen(
                scriptManager = scriptManager,
                fridaManager = fridaManager,
                onNavigateToAssetBrowser = {
                    navController.navigate(Screen.AssetBrowser.route)
                },
                onNavigateToCodeShare = {
                    navController.navigate(Screen.CodeShareBrowser.route)
                },
                onNavigateToToolbox = {
                    navController.navigate(Screen.FridaToolbox.route)
                },
                onNavigateToSettings = {
                    navController.navigate(Screen.Settings.route)
                },
                onNavigateToEditor = { scriptId ->
                    navController.navigate(Screen.ScriptEditor.createRoute(scriptId))
                },
                onNavigateToDetails = { scriptId ->
                    navController.navigate(Screen.ModuleDetails.createRoute(scriptId))
                }
            )
        }
        composable(Screen.Apps.route) {
            AppsScreen(
                viewModel = appsViewModel,
                scriptManager = scriptManager,
                fridaManager = fridaManager,
                onNavigateToDetails = { packageName ->
                    navController.navigate(Screen.AppDetails.createRoute(packageName))
                },
                onNavigateToToolbox = {
                    navController.navigate(Screen.FridaToolbox.route)
                },
                onNavigateToSettings = {
                    navController.navigate(Screen.Settings.route)
                }
            )
        }
        composable(Screen.Logs.route) {
            LogsScreen(
                fridaManager = fridaManager,
                onNavigateToSettings = {
                    navController.navigate(Screen.Settings.route)
                }
            )
        }
        composable(Screen.Settings.route) {
            SettingsScreen(settingsViewModel, onBack = {
                navController.popBackStack()
            })
        }
        composable(Screen.FridaToolbox.route) {
            FridaToolboxScreen(
                fridaManager, 
                scriptManager, 
                processViewModel, 
                shellViewModel, 
                onBack = {
                    navController.popBackStack()
                },
                onNavigateToMemoryInspector = {
                    navController.navigate(Screen.MemoryInspector.route)
                },
                onNavigateToAdvancedFrida = { packageName ->
                    navController.navigate(Screen.AdvancedFrida.createRoute(packageName))
                },
                onNavigateToIl2CppInspector = { engine ->
                    il2cppViewModel.setDumperEngine(engine)
                    navController.navigate(Screen.Il2CppInspector.route)
                },
                onNavigateToStalker = {
                    navController.navigate(Screen.StalkerToolbox.route)
                },
                onNavigateToDexDecompiler = {
                    navController.navigate(Screen.DexDecompiler.route)
                },
                onNavigateToDeviceSpoofer = {
                    navController.navigate(Screen.DeviceSpoofer.route)
                },
                onNavigateToFridaPatcher = {
                    navController.navigate(Screen.FridaPatcher.route)
                }
            )
        }
        composable(Screen.RepoBrowser.route) {
            RepoBrowserScreen(githubApiService, scriptManager, onBack = {
                navController.popBackStack()
            })
        }
        composable(Screen.CodeShareBrowser.route) {
            CodeShareBrowserScreen(codeShareApiService, scriptManager, onBack = {
                navController.popBackStack()
            })
        }
        composable(Screen.AssetBrowser.route) {
            AssetBrowserScreen(githubApiService, scriptManager, onBack = {
                navController.popBackStack()
            })
        }
        composable(Screen.ZygiskSettings.route) {
            ZygiskSettingsScreen(zygiskManager)
        }
        composable(Screen.StalkerToolbox.route) {
            StalkerToolboxScreen(fridaManager, onBack = {
                navController.popBackStack()
            })
        }
        composable(
            route = Screen.AppDetails.route,
            arguments = listOf(navArgument("packageName") { type = NavType.StringType })
        ) { backStackEntry ->
            val packageName = backStackEntry.arguments?.getString("packageName") ?: return@composable
            val appDetailsViewModel: AppDetailsViewModel = viewModel(
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return AppDetailsViewModel(packageName, scriptManager, settingsManager) as T
                    }
                }
            )
            AppDetailsScreen(packageName, scriptManager, fridaManager, appDetailsViewModel, onBack = {
                navController.popBackStack()
            })
        }
        composable(
            route = Screen.ModuleDetails.route,
            arguments = listOf(navArgument("scriptId") { type = NavType.StringType })
        ) { backStackEntry ->
            val scriptId = backStackEntry.arguments?.getString("scriptId") ?: return@composable
            ModuleDetailsScreen(scriptId, scriptManager, fridaManager, onBack = {
                navController.popBackStack()
            }, onNavigateToEditor = {
                navController.navigate(Screen.ScriptEditor.createRoute(scriptId))
            })
        }
        composable(
            route = Screen.ScriptEditor.route,
            arguments = listOf(navArgument("scriptId") { type = NavType.StringType })
        ) { backStackEntry ->
            val scriptId = backStackEntry.arguments?.getString("scriptId") ?: return@composable
            ScriptEditorScreen(scriptId, scriptManager, onBack = {
                navController.popBackStack()
            })
        }
        composable(Screen.MemoryInspector.route) {
            MemoryInspectorScreen(
                viewModel = memoryInspectorViewModel,
                onBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.Il2CppInspector.route) {
            Il2CppScreen(
                viewModel = il2cppViewModel,
                onBack = {
                    navController.popBackStack()
                },
                onNavigateToSettings = {
                    navController.navigate(Screen.Settings.route)
                }
            )
        }
        composable(Screen.DexDecompiler.route) {
            DexDecompilerScreen(
                viewModel = dexDecompilerViewModel,
                fridaManager = fridaManager,
                onBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.DeviceSpoofer.route) {
            val spooferViewModel: DeviceSpooferViewModel = koinViewModel()
            DeviceSpooferScreen(
                viewModel = spooferViewModel,
                onBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(Screen.FridaPatcher.route) {
            val patcherViewModel: FridaPatcherViewModel = viewModel(
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return FridaPatcherViewModel(scriptManager) as T
                    }
                }
            )
            FridaPatcherScreen(
                viewModel = patcherViewModel,
                onBack = {
                    navController.popBackStack()
                }
            )
        }
        composable(
            route = Screen.AdvancedFrida.route,
            arguments = listOf(navArgument("packageName") { type = NavType.StringType })
        ) { backStackEntry ->
            val packageName = backStackEntry.arguments?.getString("packageName") ?: return@composable
            AdvancedFridaScreen(
                fridaManager = fridaManager,
                viewModel = advancedFridaViewModel,
                packageName = packageName,
                onBack = {
                    navController.popBackStack()
                }
            )
        }
    }
}
