import SwiftUI
import WebKit
import UIKit
import Combine
import Network
import Foundation

@main
struct SofaRadioControllerApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

final class IOSRoomDiagnostics {
    static let shared = IOSRoomDiagnostics()

    private let queue = DispatchQueue(label: "com.sofaradio.controller.diagnostics")
    private let directory: URL
    private let currentLog: URL
    private let previousLog: URL

    private init() {
        let base = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        directory = base.appendingPathComponent("SofaRadioDiagnostics", isDirectory: true)
        currentLog = directory.appendingPathComponent("events.jsonl")
        previousLog = directory.appendingPathComponent("events.previous.jsonl")
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    func log(_ event: String) {
        queue.async {
            do {
                try FileManager.default.createDirectory(at: self.directory, withIntermediateDirectories: true)
                let attributes = try? FileManager.default.attributesOfItem(atPath: self.currentLog.path)
                let size = (attributes?[.size] as? NSNumber)?.int64Value ?? 0
                if size >= 512 * 1024 {
                    try? FileManager.default.removeItem(at: self.previousLog)
                    if FileManager.default.fileExists(atPath: self.currentLog.path) {
                        try FileManager.default.moveItem(at: self.currentLog, to: self.previousLog)
                    }
                }
                let formatter = ISO8601DateFormatter()
                let row: [String: String] = ["time": formatter.string(from: Date()), "event": event]
                var data = try JSONSerialization.data(withJSONObject: row, options: [.sortedKeys])
                data.append(0x0A)
                if FileManager.default.fileExists(atPath: self.currentLog.path) {
                    let handle = try FileHandle(forWritingTo: self.currentLog)
                    try handle.seekToEnd()
                    try handle.write(contentsOf: data)
                    try handle.close()
                } else {
                    try data.write(to: self.currentLog, options: .atomic)
                }
            } catch {
                // Local diagnostics must never interrupt discovery or playback controls.
            }
        }
    }

    func exportLog() -> URL? {
        queue.sync {
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                var data = Data()
                if let previous = try? Data(contentsOf: previousLog) { data.append(previous) }
                if let current = try? Data(contentsOf: currentLog) { data.append(current) }
                let exportURL = FileManager.default.temporaryDirectory
                    .appendingPathComponent("sofa-radio-ios-diagnostics.jsonl")
                try data.write(to: exportURL, options: .atomic)
                return exportURL
            } catch {
                return nil
            }
        }
    }
}

struct ContentView: View {
    @StateObject private var discovery = RoomDiscovery()
    @State private var diagnosticsURL: URL?
    @State private var showDiagnosticsShare = false

    var body: some View {
        Group {
            if let roomURL = discovery.roomURL {
                ZStack(alignment: .topTrailing) {
                    ControllerWebView(url: roomURL)
                        .ignoresSafeArea()
                    Menu {
                        Button("Искать телевизор снова", action: discovery.restartSearch)
                        Button("Поделиться диагностикой", action: prepareDiagnosticsShare)
                    } label: {
                        Image(systemName: "ellipsis.circle.fill")
                            .font(.system(size: 25, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(12)
                            .background(.black.opacity(0.45), in: Circle())
                    }
                    .padding(.top, 14)
                    .padding(.trailing, 14)
                }
            } else {
                VStack(spacing: 18) {
                    Text("SOFA RADIO")
                        .font(.system(size: 28, weight: .black, design: .rounded))
                        .foregroundStyle(Color(red: 0.71, green: 0.95, blue: 0.43))
                    ProgressView()
                        .tint(.white)
                    Text(discovery.status)
                        .font(.body)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.white)
                    Button("Искать телевизор снова") {
                        discovery.restartSearch()
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(Color(red: 0.71, green: 0.95, blue: 0.43))
                    .foregroundStyle(.black)
                    Button("Поделиться диагностикой") {
                        prepareDiagnosticsShare()
                    }
                    .buttonStyle(.bordered)
                }
                .padding(28)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(red: 0.06, green: 0.06, blue: 0.10))
            }
        }
        .preferredColorScheme(.dark)
        .onAppear { discovery.start() }
        .onDisappear { discovery.stop() }
        .sheet(isPresented: $showDiagnosticsShare) {
            if let url = diagnosticsURL {
                ShareLink(item: url) {
                    Label("Поделиться файлом диагностики", systemImage: "square.and.arrow.up")
                        .padding(20)
                }
            }
        }
    }

    private func prepareDiagnosticsShare() {
        diagnosticsURL = IOSRoomDiagnostics.shared.exportLog()
        showDiagnosticsShare = diagnosticsURL != nil
    }
}

final class RoomDiscovery: NSObject, ObservableObject, NetServiceBrowserDelegate, NetServiceDelegate {
    @Published private(set) var status = "Ищем телевизор Sofa Radio в домашней Wi-Fi сети…"
    @Published private(set) var roomURL: URL?

    private let browser = NetServiceBrowser()
    private let pathQueue = DispatchQueue(label: "com.sofaradio.controller.network")
    private var pathMonitor: NWPathMonitor?
    private var wifiPathSatisfied: Bool?
    private var listener: NWListener?
    private var phoneService: NetService?
    private var candidateServices: [String: NetService] = [:]
    private var resolvedServiceNames = Set<String>()
    private var started = false

    override init() {
        super.init()
        browser.delegate = self
    }

    func start() {
        guard !started else { return }
        started = true
        IOSRoomDiagnostics.shared.log("ios_controller.started")
        roomURL = nil
        status = "Ищем телевизор Sofa Radio в домашней Wi-Fi сети…"
        startNetworkMonitor()
        startBonjourDiscovery()
    }

    private func startNetworkMonitor() {
        let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
        pathMonitor = monitor
        monitor.pathUpdateHandler = { [weak self] path in
            let available = path.status == .satisfied
            DispatchQueue.main.async {
                guard let self = self, self.started else { return }
                if self.wifiPathSatisfied == available { return }
                self.wifiPathSatisfied = available
                if available {
                    IOSRoomDiagnostics.shared.log("network.wifi_available")
                    self.restartBonjourDiscovery()
                } else {
                    IOSRoomDiagnostics.shared.log("network.wifi_lost")
                    self.stopBonjourDiscovery()
                    self.roomURL = nil
                    self.status = "iPhone отключился от Wi-Fi. Ожидаем домашнюю сеть…"
                }
            }
        }
        monitor.start(queue: pathQueue)
    }

    private func startBonjourDiscovery() {
        IOSRoomDiagnostics.shared.log("mdns.tv_search_started")
        startPhonePresence()
        browser.searchForServices(ofType: "_sofaradio._tcp.", inDomain: "local.")
    }

    private func restartBonjourDiscovery() {
        stopBonjourDiscovery()
        roomURL = nil
        status = "Ищем телевизор Sofa Radio в домашней Wi-Fi сети…"
        startBonjourDiscovery()
    }

    private func stopBonjourDiscovery() {
        browser.stop()
        phoneService?.stop()
        phoneService = nil
        listener?.cancel()
        listener = nil
        candidateServices.removeAll()
        resolvedServiceNames.removeAll()
    }

    func restartSearch() {
        stop()
        start()
    }

    private func startPhonePresence() {
        do {
            let listener = try NWListener(using: .tcp, on: .any)
            self.listener = listener
            listener.newConnectionHandler = { connection in
                connection.cancel()
            }
            listener.stateUpdateHandler = { [weak self] state in
                guard case .ready = state, let port = self?.listener?.port?.rawValue else { return }
                DispatchQueue.main.async {
                    self?.publishPhonePresence(port: Int32(port))
                }
            }
            listener.start(queue: .main)
        } catch {
            IOSRoomDiagnostics.shared.log("mdns.phone_presence_start_failed")
            status = "Поиск телевизора продолжается; объявить присутствие телефона не удалось."
        }
    }

    private func publishPhonePresence(port: Int32) {
        guard port > 0, phoneService == nil else { return }
        let name = "Sofa-Radio-iOS-" + String(UUID().uuidString.prefix(6))
        let service = NetService(domain: "local.", type: "_sofaradio-controller._tcp.",
                                 name: name, port: port)
        let txt = NetService.data(fromTXTRecord: ["protocol": Data("1".utf8)])
        service.setTXTRecord(txt)
        service.delegate = self
        phoneService = service
        service.publish()
    }

    func netServiceDidPublish(_ sender: NetService) {
        IOSRoomDiagnostics.shared.log("mdns.phone_service_published")
    }

    func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        IOSRoomDiagnostics.shared.log("mdns.phone_service_publish_failed")
    }

    func netServiceBrowserWillSearch(_ browser: NetServiceBrowser) {
        DispatchQueue.main.async {
            if self.roomURL == nil {
                self.status = "Ищем телевизор Sofa Radio в этой Wi-Fi сети…"
            }
        }
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard service.type == "_sofaradio._tcp." else { return }
        IOSRoomDiagnostics.shared.log("mdns.tv_service_found")
        let key = service.name + "|" + service.domain
        guard !resolvedServiceNames.contains(key) else { return }
        resolvedServiceNames.insert(key)
        candidateServices[key] = service
        service.delegate = self
        service.resolve(withTimeout: 8.0)
        DispatchQueue.main.async {
            if self.roomURL == nil {
                self.status = "Телевизор найден. Получаем локальный адрес комнаты…"
            }
        }
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        let key = service.name + "|" + service.domain
        candidateServices.removeValue(forKey: key)
        resolvedServiceNames.remove(key)
        DispatchQueue.main.async {
            if self.roomURL == nil {
                self.status = "Телевизор временно не виден. Продолжаем поиск…"
            }
        }
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard roomURL == nil,
              let host = sender.hostName?.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased(),
              !host.isEmpty,
              sender.port > 0,
              let data = sender.txtRecordData(),
              let tokenData = NetService.dictionary(fromTXTRecord: data)["token"],
              let token = String(data: tokenData, encoding: .utf8),
              !token.isEmpty else {
            DispatchQueue.main.async {
                if self.roomURL == nil {
                    self.status = "Телевизор обнаружен, но данные комнаты не получены. Обновите приложение на ТВ."
                }
            }
            return
        }

        var components = URLComponents()
        components.scheme = "http"
        components.host = host
        components.port = sender.port
        components.path = "/"
        components.queryItems = [URLQueryItem(name: "token", value: token)]
        guard let url = components.url else { return }

        IOSRoomDiagnostics.shared.log("mdns.tv_service_resolved")
        DispatchQueue.main.async {
            guard self.roomURL == nil else { return }
            self.roomURL = url
            self.status = "Подключено к " + sender.name
            IOSRoomDiagnostics.shared.log("ios.room_controller_opened")
        }
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        IOSRoomDiagnostics.shared.log("mdns.tv_resolve_failed")
        DispatchQueue.main.async {
            if self.roomURL == nil {
                self.status = "Не удалось разрешить адрес телевизора. Продолжаем поиск…"
            }
        }
    }

    func stop() {
        guard started else { return }
        started = false
        IOSRoomDiagnostics.shared.log("ios_controller.stopped")
        stopBonjourDiscovery()
        pathMonitor?.cancel()
        pathMonitor = nil
        wifiPathSatisfied = nil
    }
}

struct ControllerWebView: UIViewRepresentable {
    let url: URL

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.isOpaque = false
        view.backgroundColor = UIColor(red: 0.06, green: 0.06, blue: 0.10, alpha: 1)
        view.scrollView.backgroundColor = view.backgroundColor
        view.load(URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData))
        return view
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        if webView.url != url {
            webView.load(URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData))
        }
    }
}
