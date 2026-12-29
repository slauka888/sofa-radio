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

struct ContentView: View {
    @StateObject private var discovery = RoomDiscovery()

    var body: some View {
        Group {
            if let roomURL = discovery.roomURL {
                ControllerWebView(url: roomURL)
                    .ignoresSafeArea()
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
                }
                .padding(28)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(red: 0.06, green: 0.06, blue: 0.10))
            }
        }
        .preferredColorScheme(.dark)
        .onAppear { discovery.start() }
        .onDisappear { discovery.stop() }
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
                    self.restartBonjourDiscovery()
                } else {
                    self.stopBonjourDiscovery()
                    self.roomURL = nil
                    self.status = "iPhone отключился от Wi-Fi. Ожидаем домашнюю сеть…"
                }
            }
        }
        monitor.start(queue: pathQueue)
    }

    private func startBonjourDiscovery() {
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

    func netServiceBrowserWillSearch(_ browser: NetServiceBrowser) {
        DispatchQueue.main.async {
            if self.roomURL == nil {
                self.status = "Ищем телевизор Sofa Radio в этой Wi-Fi сети…"
            }
        }
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard service.type == "_sofaradio._tcp." else { return }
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

        DispatchQueue.main.async {
            guard self.roomURL == nil else { return }
            self.roomURL = url
            self.status = "Подключено к " + sender.name
        }
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        DispatchQueue.main.async {
            if self.roomURL == nil {
                self.status = "Не удалось разрешить адрес телевизора. Продолжаем поиск…"
            }
        }
    }

    func stop() {
        guard started else { return }
        started = false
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
