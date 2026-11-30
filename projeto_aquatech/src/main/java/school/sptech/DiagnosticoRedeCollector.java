package school.sptech;

import org.springframework.jdbc.core.JdbcTemplate;
import oshi.SystemInfo;
import oshi.hardware.NetworkIF;

import java.net.InetAddress;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

public class DiagnosticoRedeCollector {

    private static final long INTERVALO_MS = 5000L;
    private static final String HOST_ALVO_LATENCIA = System.getenv("SCADA_PING_HOST");

    private static final String SQL_TELEMETRIA_REDE =
            "INSERT INTO diagnostico_telemetria (" +
                    "fk_maquina, data_hora, rede_download_mbps, rede_upload_mbps, " +
                    "rede_latencia_ms, rede_erros_pacotes" +
                    ") VALUES (?, ?, ?, ?, ?, ?) " +
                    "ON DUPLICATE KEY UPDATE " +
                    "rede_download_mbps = COALESCE(VALUES(rede_download_mbps), rede_download_mbps), " +
                    "rede_upload_mbps = COALESCE(VALUES(rede_upload_mbps), rede_upload_mbps), " +
                    "rede_latencia_ms = COALESCE(VALUES(rede_latencia_ms), rede_latencia_ms), " +
                    "rede_erros_pacotes = COALESCE(VALUES(rede_erros_pacotes), rede_erros_pacotes)";

    public void iniciarMonitoramento() {
        SystemInfo sistema = new SystemInfo();
        DBConnectionProvider dbProvider = new DBConnectionProvider();
        JdbcTemplate connection = dbProvider.getConnection();

        System.out.println("AQUASHIELD - COLETOR DE DIAGNOSTICO DE REDE");

        Integer idMaquina = null;
        NetworkIF interfaceAlvo = null;

        List<NetworkIF> interfaces = sistema.getHardware().getNetworkIFs();
        for (NetworkIF iface : interfaces) {
            String macTemp = iface.getMacaddr();
            if (macTemp != null && !macTemp.isBlank()) {
                String macBusca = macTemp.replace(":", "")
                        .replace("-", "")
                        .trim()
                        .toUpperCase();

                List<Integer> maquinas = connection.queryForList(
                        "SELECT id FROM maquina " +
                                "WHERE REPLACE(REPLACE(UPPER(mac_address), ':', ''), '-', '') = ? " +
                                "AND ativo = 1 LIMIT 1",
                        Integer.class,
                        macBusca
                );

                if (!maquinas.isEmpty()) {
                    idMaquina = maquinas.get(0);
                    interfaceAlvo = iface;
                    break;
                }
            }
        }

        if (idMaquina == null || interfaceAlvo == null) {
            System.out.println("ATENCAO: Maquina nao encontrada ou inativa no banco.");
            return;
        }

        System.out.println("Maquina vinculada (ID: " + idMaquina + ") | Interface: " + interfaceAlvo.getName());

        while (true) {
            try {
                interfaceAlvo.updateAttributes();
                long bytesRecvAntes = interfaceAlvo.getBytesRecv();
                long bytesSentAntes = interfaceAlvo.getBytesSent();
                long errosAntes = interfaceAlvo.getInErrors() + interfaceAlvo.getOutErrors();

                Thread.sleep(INTERVALO_MS);

                interfaceAlvo.updateAttributes();
                long bytesRecvDepois = interfaceAlvo.getBytesRecv();
                long bytesSentDepois = interfaceAlvo.getBytesSent();
                long errosDepois = interfaceAlvo.getInErrors() + interfaceAlvo.getOutErrors();

                double segundos = INTERVALO_MS / 1000.0;
                double downloadMbps = Math.max(0.0,
                        ((bytesRecvDepois - bytesRecvAntes) * 8.0) / 1_000_000.0 / segundos);
                double uploadMbps = Math.max(0.0,
                        ((bytesSentDepois - bytesSentAntes) * 8.0) / 1_000_000.0 / segundos);
                int errosCiclo = (int) Math.max(0L, errosDepois - errosAntes);

                Double latenciaMs = medirLatenciaMs(HOST_ALVO_LATENCIA);
                Timestamp dataHoraAtual = obterTimestampAtual();

                connection.update(
                        SQL_TELEMETRIA_REDE,
                        idMaquina,
                        dataHoraAtual,
                        arredondar2Casas(downloadMbps),
                        arredondar2Casas(uploadMbps),
                        latenciaMs,
                        errosCiclo
                );

                System.out.printf("[%s] Rede salva | Down: %.2f Mbps | Up: %.2f Mbps | Latencia: %s | Erros: %d%n",
                        dataHoraAtual,
                        downloadMbps,
                        uploadMbps,
                        latenciaMs != null ? String.format("%.2f ms", latenciaMs) : "N/A",
                        errosCiclo);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                System.out.println("Coletor de rede encerrado.");
                break;
            } catch (Exception e) {
                System.out.println("Erro durante ciclo de captura de rede: " + e.getMessage());
            }
        }
    }

    private Timestamp obterTimestampAtual() {
        ZoneId fusoBrasil = ZoneId.of("America/Sao_Paulo");
        LocalDateTime agoraLocal = LocalDateTime.now(fusoBrasil).withNano(0);
        return Timestamp.valueOf(agoraLocal);
    }

    private Double medirLatenciaMs(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        try {
            long inicioNs = System.nanoTime();
            boolean alcancavel = InetAddress.getByName(host.trim()).isReachable(1500);
            long decorridoNs = System.nanoTime() - inicioNs;
            if (!alcancavel) {
                return null;
            }
            return arredondar2Casas(decorridoNs / 1_000_000.0);
        } catch (Exception e) {
            return null;
        }
    }

    private double arredondar2Casas(double valor) {
        return Math.round(valor * 100.0) / 100.0;
    }
}