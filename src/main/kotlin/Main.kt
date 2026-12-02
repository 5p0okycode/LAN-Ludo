import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import LanLudo.client as client
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf

fun main() = application {
    val client = remember { client.GameClient("192.168.1.10", 9002) } // set host IP here
    var connectName by remember { mutableStateOf("") }
    var connected by remember { mutableStateOf(false) }

    Window(onCloseRequest = ::exitApplication, title = "Ludo LAN") {
        MaterialTheme {
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    !connected -> TitleScreen(
                    name = connectName,
                    onNameChange = { connectName = it },
                    onHost = { scope.launch { client.connect(connectName); connected = true } },
                    onJoin = { scope.launch { client.connect(connectName); connected = true } },
                )
                s.inLobby -> LobbyScreen(client, s)
                else -> GameScreen(client, s)
                }
                // Overlay is on top and only visible when a mini-game is active.
                MiniGameOverlay(controller = client.mini, myId = client.myId)
            }
        }
    }
}