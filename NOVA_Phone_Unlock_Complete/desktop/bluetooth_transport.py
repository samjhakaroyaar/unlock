"""NOVA Phone Unlock — Bluetooth RFCOMM Transport (PySide6.QtBluetooth).

Runs a Bluetooth Serial Port Profile (RFCOMM) server using the custom NOVA UUID
(7a6b2f90-4c8d-4e3a-9c52-8e1f0d2b4a10) so a paired Android phone can unlock or lock
the PC over nearby Bluetooth even without Wi-Fi.

Uses newline-delimited JSON routed directly into security_core.ProtocolProcessor.
"""
from __future__ import annotations

import json
from typing import Optional

from PySide6.QtCore import QObject, Signal

from security_core import BT_SERVICE_UUID, ProtocolProcessor

try:
    from PySide6.QtBluetooth import (
        QBluetoothAddress,
        QBluetoothLocalDevice,
        QBluetoothServer,
        QBluetoothServiceInfo,
        QBluetoothSocket,
        QBluetoothUuid,
    )
    QT_BLUETOOTH_AVAILABLE = True
except Exception:
    QT_BLUETOOTH_AVAILABLE = False


class BluetoothUnlockServer(QObject):
    status_changed = Signal(str)

    def __init__(self, processor: ProtocolProcessor, parent: Optional[QObject] = None):
        super().__init__(parent)
        self.processor = processor
        self.server = None
        self.service_info = None
        self.clients: list = []
        self.buffers: dict[int, bytes] = {}
        self.local_address = ""

    @staticmethod
    def is_supported() -> bool:
        if not QT_BLUETOOTH_AVAILABLE:
            return False
        try:
            local = QBluetoothLocalDevice()
            return local.isValid()
        except Exception:
            return False

    def start(self) -> tuple[bool, str]:
        if not QT_BLUETOOTH_AVAILABLE:
            msg = "QtBluetooth module not available in this PySide6 installation."
            self.status_changed.emit(msg)
            return False, msg

        try:
            local = QBluetoothLocalDevice()
            if not local.isValid():
                msg = "No Bluetooth adapter found (or Bluetooth is turned off)."
                self.status_changed.emit(msg)
                return False, msg

            if local.hostMode() == QBluetoothLocalDevice.HostPoweredOff:
                msg = "Bluetooth is turned off in Windows Settings."
                self.status_changed.emit(msg)
                return False, msg

            self.local_address = local.address().toString()
            self.server = QBluetoothServer(QBluetoothServiceInfo.RfcommProtocol, self)
            self.server.newConnection.connect(self._on_client_connected)

            uuid_obj = QBluetoothUuid(BT_SERVICE_UUID)
            self.service_info = self.server.listen(uuid_obj, "NOVA Phone Unlock")
            if not self.service_info or not self.service_info.isValid():
                # Fallback: bind to any RFCOMM port and register SDP record manually
                if not self.server.listen(QBluetoothAddress()):
                    msg = f"Failed to start Bluetooth RFCOMM listener: {self.server.error()}"
                    self.status_changed.emit(msg)
                    return False, msg
                info = QBluetoothServiceInfo()
                info.setAttribute(QBluetoothServiceInfo.ServiceName, "NOVA Phone Unlock")
                info.setAttribute(
                    QBluetoothServiceInfo.ServiceDescription,
                    "Biometric phone unlock service for NOVA",
                )
                info.setServiceUuid(uuid_obj)
                # Register protocol descriptor (L2CAP + RFCOMM channel)
                proto_list = [
                    [QBluetoothUuid(QBluetoothUuid.ProtocolUuid.L2cap)],
                    [
                        QBluetoothUuid(QBluetoothUuid.ProtocolUuid.Rfcomm),
                        self.server.serverPort(),
                    ],
                ]
                info.setAttribute(QBluetoothServiceInfo.ProtocolDescriptorList, proto_list)
                info.setAttribute(
                    QBluetoothServiceInfo.ServiceClassIds,
                    [uuid_obj, QBluetoothUuid(QBluetoothUuid.ServiceClassUuid.SerialPort)],
                )
                info.registerService(local.address())
                self.service_info = info

            msg = f"Bluetooth RFCOMM active ({self.local_address})"
            self.status_changed.emit(msg)
            return True, msg
        except Exception as exc:
            msg = f"Bluetooth error: {exc}"
            self.status_changed.emit(msg)
            return False, msg

    def _on_client_connected(self) -> None:
        if not self.server:
            return
        while self.server.hasPendingConnections():
            sock = self.server.nextPendingConnection()
            if not sock:
                continue
            self.clients.append(sock)
            self.buffers[id(sock)] = b""
            sock.readyRead.connect(lambda s=sock: self._on_ready_read(s))
            sock.disconnected.connect(lambda s=sock: self._on_disconnected(s))

    def _on_ready_read(self, sock) -> None:
        key = id(sock)
        chunk = bytes(sock.readAll())
        buf = self.buffers.get(key, b"") + chunk
        while b"\n" in buf:
            line, buf = buf.split(b"\n", 1)
            line = line.strip()
            if not line:
                continue
            response = self._process_line(line)
            try:
                sock.write((json.dumps(response) + "\n").encode("utf-8"))
            except Exception:
                pass
        self.buffers[key] = buf[-16384:]

    def _process_line(self, line: bytes) -> dict:
        try:
            req = json.loads(line.decode("utf-8"))
            action = str(req.get("action", "")).strip()
            payload = req.get("payload", {}) if isinstance(req.get("payload"), dict) else req
            status_code, body = self.processor.handle_action(action, payload, transport="bluetooth")
            return {"status": status_code, "body": body}
        except Exception as exc:
            return {"status": 400, "body": {"error": "invalid_bluetooth_message", "detail": str(exc)[:100]}}

    def _on_disconnected(self, sock) -> None:
        self.buffers.pop(id(sock), None)
        if sock in self.clients:
            self.clients.remove(sock)
        sock.deleteLater()

    def stop(self) -> None:
        for sock in list(self.clients):
            try:
                sock.disconnectFromService()
                sock.deleteLater()
            except Exception:
                pass
        self.clients.clear()
        self.buffers.clear()
        if self.service_info:
            try:
                self.service_info.unregisterService()
            except Exception:
                pass
            self.service_info = None
        if self.server:
            try:
                self.server.close()
                self.server.deleteLater()
            except Exception:
                pass
            self.server = None
        self.status_changed.emit("Bluetooth stopped")
