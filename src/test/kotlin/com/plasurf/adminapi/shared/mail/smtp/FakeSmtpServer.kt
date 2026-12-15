package com.plasurf.adminapi.shared.mail.smtp

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

/** 접속 하나를 받는 가짜 SMTP 서버. Mailpit으로는 만들 수 없는 거절과 응답 유실을 만든다. 회원 API의 같은 이름 클래스를 옮겼다. */
class FakeSmtpServer(
    private val behavior: Behavior,
) : AutoCloseable {
    enum class Behavior {
        DISCONNECT_AT_MAIL,
        DISCONNECT_AT_RECIPIENT,
        DISCONNECT_AT_DATA,
        ACCEPT_THEN_DISCONNECT,
        ACCEPT_THEN_IGNORE_QUIT,
        DISCONNECT_AFTER_DATA,
        SILENT_AFTER_DATA,
        REJECT_AFTER_DATA,
        REJECT_RECIPIENT,
    }

    private val server = ServerSocket(0)

    /** 클라이언트가 보낸 명령 줄. 본문은 담지 않는다. */
    val commands: MutableList<String> = CopyOnWriteArrayList()

    val port: Int get() = server.localPort

    init {
        Thread.ofVirtual().start(::serve)
    }

    override fun close() = server.close()

    private fun serve() {
        try {
            server.accept().use { socket ->
                val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val out = socket.getOutputStream()
                reply(out, "220 fake")
                while (true) {
                    val line = input.readLine() ?: return
                    commands += line
                    if (disconnectsAt(line)) return
                    when {
                        line.startsWith("EHLO") -> {
                            reply(out, "250-fake\r\n250 AUTH PLAIN LOGIN")
                        }

                        line.startsWith("AUTH") -> {
                            reply(out, "235 ok")
                        }

                        line.startsWith("RCPT") && behavior == Behavior.REJECT_RECIPIENT -> {
                            reply(out, "550 no such user")
                        }

                        line == "DATA" -> {
                            reply(out, "354 go ahead")
                            do {
                                // 본문 끝(.)을 보내기 전에 클라이언트가 끊었다.
                                val body = input.readLine() ?: return
                            } while (body != ".")
                            if (behavior == Behavior.DISCONNECT_AFTER_DATA) return
                            if (behavior == Behavior.SILENT_AFTER_DATA) {
                                input.readLine()
                                return
                            }
                            reply(out, if (behavior == Behavior.REJECT_AFTER_DATA) "554 rejected" else "250 queued")
                            if (behavior == Behavior.ACCEPT_THEN_DISCONNECT) return
                        }

                        // 답하지 않고 연결도 닫지 않는다. 클라이언트가 끊을 때까지 읽는다.
                        line == "QUIT" && behavior == Behavior.ACCEPT_THEN_IGNORE_QUIT -> {
                            continue
                        }

                        else -> {
                            reply(out, "250 ok")
                        }
                    }
                }
            }
        } catch (e: IOException) {
            // 클라이언트가 먼저 끊었거나 테스트가 서버를 닫았다. 결과는 테스트가 발송기 쪽에서 확인한다.
        }
    }

    /** 해당 명령에 답하지 않고 끊는 경우. */
    private fun disconnectsAt(line: String) =
        when (behavior) {
            Behavior.DISCONNECT_AT_MAIL -> line.startsWith("MAIL")
            Behavior.DISCONNECT_AT_RECIPIENT -> line.startsWith("RCPT")
            Behavior.DISCONNECT_AT_DATA -> line == "DATA"
            else -> false
        }

    private fun reply(
        out: OutputStream,
        line: String,
    ) {
        out.write("$line\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }
}
