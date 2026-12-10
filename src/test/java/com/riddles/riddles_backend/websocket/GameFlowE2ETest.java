package com.riddles.riddles_backend.websocket;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.riddles.riddles_backend.Level;
import com.riddles.riddles_backend.Question;
import com.riddles.riddles_backend.QuestionBank;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ponta a ponta: sobe o servidor de verdade numa porta livre e conversa com ele por
 * WebSocket, como os celulares fazem. Usa o banco real de questões e o relógio real.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GameFlowE2ETest {

    private static final long TIMEOUT_MS = 8000;
    private static final Gson GSON = new Gson();
    /** Gabarito do banco real, para o teste saber qual alternativa está certa. */
    private static final Map<String, Integer> ANSWERS = new java.util.HashMap<>();
    static {
        QuestionBank bank = QuestionBank.loadDefault();
        for (Level level : Level.values()) {
            for (Question q : bank.forLevel(level)) ANSWERS.put(q.id, q.answer);
        }
    }

    @Value("${local.server.port}")
    int port;

    private final List<Phone> phones = new ArrayList<>();

    /** Um celular conectado: guarda tudo o que o servidor manda, em ordem. */
    static class Phone extends TextWebSocketHandler {
        final BlockingQueue<JsonObject> inbox = new LinkedBlockingQueue<>();
        WebSocketSession session;
        String id;
        String token;

        @Override
        protected void handleTextMessage(WebSocketSession s, TextMessage m) {
            inbox.add(JsonParser.parseString(m.getPayload()).getAsJsonObject());
        }

        void send(Object... keyValues) throws Exception {
            Map<String, Object> msg = new LinkedHashMap<>();
            for (int i = 0; i < keyValues.length; i += 2) msg.put((String) keyValues[i], keyValues[i + 1]);
            sendRaw(GSON.toJson(msg));
        }

        void sendRaw(String text) throws Exception {
            session.sendMessage(new TextMessage(text));
        }

        /** Espera a próxima mensagem do tipo ("*" = qualquer) que passa no filtro, descartando as outras. */
        JsonObject await(String type, Predicate<JsonObject> filter) throws InterruptedException {
            long deadline = System.currentTimeMillis() + TIMEOUT_MS;
            while (true) {
                long left = deadline - System.currentTimeMillis();
                JsonObject m = left > 0 ? inbox.poll(left, TimeUnit.MILLISECONDS) : null;
                if (m == null) fail("Não chegou " + type + " em " + TIMEOUT_MS + " ms");
                boolean typeOk = "*".equals(type) || type.equals(m.get("type").getAsString());
                if (typeOk && filter.test(m)) return m;
            }
        }

        JsonObject await(String type) throws InterruptedException {
            return await(type, m -> true);
        }

        JsonObject awaitError(String code) throws InterruptedException {
            return await("ERROR", m -> code.equals(m.get("code").getAsString()));
        }
    }

    Phone connect() throws Exception {
        Phone phone = new Phone();
        phone.session = new StandardWebSocketClient()
                .execute(phone, "ws://localhost:" + port + "/ws")
                .get(5, TimeUnit.SECONDS);
        phones.add(phone);
        return phone;
    }

    @AfterEach
    void closeAll() throws Exception {
        for (Phone p : phones) {
            if (p.session.isOpen()) p.session.close();
        }
    }

    // ------------------------------------------------------------------ utilitários

    /** Cria uma sala Normal com este celular como host; devolve o código. */
    String create(Phone host, String nickname) throws Exception {
        host.send("type", "CREATE", "nickname", nickname, "level", "normal");
        JsonObject joined = host.await("JOINED");
        host.id = joined.get("playerId").getAsString();
        host.token = joined.get("token").getAsString();
        return joined.get("roomCode").getAsString();
    }

    void join(Phone phone, String room, String nickname) throws Exception {
        phone.send("type", "JOIN", "room", room.toLowerCase(), "nickname", nickname); // código aceita minúsculas
        JsonObject joined = phone.await("*", m -> m.get("type").getAsString().matches("JOINED|ERROR"));
        if (joined.get("type").getAsString().equals("ERROR")) fail(nickname + " não conseguiu entrar: " + joined);
        assertEquals(room, joined.get("roomCode").getAsString());
        phone.id = joined.get("playerId").getAsString();
        phone.token = joined.get("token").getAsString();
    }

    /** Todos apertam "Estou pronto"; quando o host vê todos prontos, ele começa. */
    void startGame(Phone host, Phone... others) throws Exception {
        List<Phone> all = new ArrayList<>(List.of(others));
        all.add(host);
        for (Phone p : all) p.send("type", "READY", "ready", true);
        host.await("ROOM", m -> all.stream().allMatch(p -> {
            JsonObject v = playerIn(m, p.id);
            return v != null && v.get("ready").getAsBoolean();
        }));
        host.send("type", "START");
    }

    static List<Integer> options(JsonObject questionMsg) {
        List<Integer> list = new ArrayList<>();
        for (JsonElement e : questionMsg.getAsJsonObject("question").getAsJsonArray("options")) list.add(e.getAsInt());
        return list;
    }

    static String questionId(JsonObject questionMsg) {
        return questionMsg.getAsJsonObject("question").get("id").getAsString();
    }

    static boolean contains(JsonArray ids, String id) {
        for (JsonElement e : ids) if (e.getAsString().equals(id)) return true;
        return false;
    }

    /** O jogador está na sala e desconectado (o "reconectando" do lobby). */
    static boolean offline(JsonObject msg, String id) {
        JsonObject p = playerIn(msg, id);
        return p != null && !p.get("connected").getAsBoolean();
    }

    static JsonObject playerIn(JsonObject msg, String id) {
        for (JsonElement e : msg.getAsJsonArray("players")) {
            if (e.getAsJsonObject().get("id").getAsString().equals(id)) return e.getAsJsonObject();
        }
        return null;
    }

    // ------------------------------------------------------------------ cenários

    @Test
    void partidaCompletaComErroPausaENovaTentativa() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");

        JsonObject lobby = ana.await("ROOM", m -> m.getAsJsonArray("players").size() == 2);
        assertEquals("LOBBY", lobby.get("state").getAsString());
        assertEquals(ana.id, lobby.get("hostId").getAsString());

        startGame(ana, bia);
        JsonObject q = bia.await("QUESTION");
        ana.await("QUESTION");
        assertEquals(1, q.get("number").getAsInt());
        assertFalse(q.getAsJsonObject("question").has("answer"), "a resposta não vai para o celular");
        String qid = questionId(q);
        List<Integer> opts = options(q);
        assertEquals(4, opts.size());

        int certa = ANSWERS.get(qid);
        int errada = opts.stream().filter(v -> v != certa).findFirst().orElseThrow();

        // Bia erra: recebe WRONG com a pausa, e Ana vê Bia em pausa no placar.
        bia.send("type", "ANSWER", "questionId", qid, "value", errada);
        assertEquals(GameRoom.COOLDOWN_MS, bia.await("WRONG").get("cooldownMs").getAsLong());
        JsonObject locked = ana.await("LOCKED", m -> contains(m.getAsJsonArray("lockedIds"), bia.id));
        assertEquals(qid, locked.get("questionId").getAsString());

        // Durante a pausa, nem a resposta certa é aceita.
        long inicio = System.currentTimeMillis();
        bia.send("type", "ANSWER", "questionId", qid, "value", certa);
        bia.awaitError("LOCKED");

        // A pausa acaba sozinha, em pouco tempo, e Bia acerta.
        bia.await("LOCKED", m -> !contains(m.getAsJsonArray("lockedIds"), bia.id));
        long pausa = System.currentTimeMillis() - inicio;
        assertTrue(pausa <= GameRoom.COOLDOWN_MS + 1000, "a pausa é curta: " + pausa + " ms");
        bia.send("type", "ANSWER", "questionId", qid, "value", certa);
        JsonObject reveal = bia.await("REVEAL");
        assertEquals(bia.id, reveal.get("winnerId").getAsString());
        assertEquals(certa, reveal.get("answer").getAsInt());
        JsonObject revealAna = ana.await("REVEAL");
        assertEquals(1, playerIn(revealAna, bia.id).get("score").getAsInt());
        assertEquals(0, playerIn(revealAna, ana.id).get("score").getAsInt());

        assertEquals(2, ana.await("QUESTION").get("number").getAsInt(), "depois da revelação vem a próxima");
    }

    @Test
    void quemReconectaComOTokenVoltaParaAPerguntaAtual() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        startGame(ana, bia);
        String qid = questionId(bia.await("QUESTION"));

        // Outra conexão com o token da Bia (outra aba): a antiga é encerrada.
        Phone bia2 = connect();
        bia2.send("type", "RESUME", "room", room, "token", bia.token);
        JsonObject joined = bia2.await("JOINED");
        assertTrue(joined.get("resumed").getAsBoolean());
        assertEquals(bia.id, joined.get("playerId").getAsString());
        assertEquals(qid, questionId(bia2.await("QUESTION")));

        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (bia.session.isOpen() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertFalse(bia.session.isOpen(), "a conexão antiga é fechada");

        // A conexão nova segue jogando.
        bia2.send("type", "ANSWER", "questionId", qid, "value", "quatro");
        bia2.awaitError("INVALID_OPTION");
    }

    @Test
    void conexaoQueCaiApareceComoDesconectadaEPodeVoltar() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");

        bia.session.close();
        ana.await("ROOM", m -> offline(m, bia.id));

        Phone volta = connect();
        volta.send("type", "RESUME", "room", room, "token", bia.token);
        assertTrue(volta.await("JOINED").get("resumed").getAsBoolean());
        ana.await("ROOM", m -> playerIn(m, bia.id).get("connected").getAsBoolean());
    }

    @Test
    void celularQueSaiuPeloVoltarNoMeioDaPartidaEReconhecidoEVoltaComOutroNome() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        startGame(ana, bia);
        JsonObject q = bia.await("QUESTION");
        String qid = questionId(q);

        // Bia faz um ponto e depois sai da página pelo botão voltar.
        bia.send("type", "ANSWER", "questionId", qid, "value", ANSWERS.get(qid));
        bia.await("REVEAL");
        bia.session.close();
        ana.await("ROOM", m -> offline(m, bia.id));

        // A página abre de novo: o celular pergunta se ainda tem lugar, sem reconectar.
        Phone voltou = connect();
        voltou.send("type", "CHECK", "room", room.toLowerCase(), "token", bia.token);
        JsonObject sessao = voltou.await("SESSION");
        assertEquals(room, sessao.get("roomCode").getAsString());
        assertEquals("Bia", sessao.get("nickname").getAsString());
        assertTrue(sessao.get("state").getAsString().matches("PLAYING|REVEAL"));
        assertTrue(voltou.inbox.stream().noneMatch(m -> m.get("type").getAsString().equals("JOINED")),
                "só conferir não reconecta");

        // Tenta um apelido que já é de outra pessoa: recusado, continua fora.
        voltou.send("type", "RESUME", "room", room, "token", bia.token, "nickname", "ana");
        voltou.awaitError("NICK_TAKEN");

        // Volta com outro apelido: mesmo lugar, mesmos pontos, e todos veem o nome novo.
        voltou.send("type", "RESUME", "room", room, "token", bia.token, "nickname", "Bianca");
        JsonObject joined = voltou.await("JOINED");
        assertTrue(joined.get("resumed").getAsBoolean());
        assertEquals(bia.id, joined.get("playerId").getAsString());
        JsonObject sala = ana.await("ROOM", m -> {
            JsonObject p = playerIn(m, bia.id);
            return p != null && p.get("connected").getAsBoolean();
        });
        JsonObject eu = playerIn(sala, bia.id);
        assertEquals("Bianca", eu.get("nickname").getAsString());
        assertEquals(1, eu.get("score").getAsInt(), "o ponto feito antes de sair continua");

        JsonObject pergunta = voltou.await("QUESTION");
        voltou.send("type", "ANSWER", "questionId", questionId(pergunta), "value", ANSWERS.get(questionId(pergunta)));
        assertEquals(bia.id, voltou.await("REVEAL").get("winnerId").getAsString(), "segue jogando normalmente");
    }

    @Test
    void celularDesconhecidoOuSalaQueAcabouNaoEReconhecido() throws Exception {
        Phone ana = connect();
        String room = create(ana, "Ana");

        Phone outro = connect();
        outro.send("type", "CHECK", "room", room, "token", "token-de-outro-celular");
        outro.awaitError("RESUME_FAILED");
        outro.send("type", "CHECK", "room", "ZZZZZ", "token", ana.token);
        outro.awaitError("RESUME_FAILED");
        outro.send("type", "CHECK");
        outro.awaitError("RESUME_FAILED");
    }

    @Test
    void sairDaSalaPelaTelaDeVoltaSemReconectar() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        bia.session.close();
        ana.await("ROOM", m -> offline(m, bia.id));

        Phone voltou = connect();
        voltou.send("type", "LEAVE", "room", room, "token", bia.token);
        JsonObject sala = ana.await("ROOM", m -> m.getAsJsonArray("players").size() == 1);
        assertNull(playerIn(sala, bia.id));
        assertTrue(voltou.inbox.stream().noneMatch(m -> m.get("type").getAsString().equals("JOINED")),
                "sair não reconecta antes");

        voltou.send("type", "CHECK", "room", room, "token", bia.token);
        voltou.awaitError("RESUME_FAILED");
    }

    @Test
    void quemSaiDaSalaSomeDoLobbyEOHostPassaAdiante() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        ana.await("ROOM", m -> m.getAsJsonArray("players").size() == 2);

        ana.send("type", "LEAVE");
        JsonObject sala = bia.await("ROOM", m -> m.getAsJsonArray("players").size() == 1);
        assertEquals(bia.id, sala.get("hostId").getAsString());
    }

    @Test
    void sairPeloBotaoNoLobbyEEntrarDeNovoComOMesmoApelido() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");

        bia.send("type", "LEAVE");
        ana.await("ROOM", m -> m.getAsJsonArray("players").size() == 1);
        join(bia, room, "Bia");

        JsonObject sala = ana.await("ROOM", m -> playerIn(m, bia.id) != null);
        assertEquals(2, sala.getAsJsonArray("players").size());
        assertTrue(playerIn(sala, bia.id).get("connected").getAsBoolean());
        startGame(ana, bia);
        bia.await("QUESTION");
    }

    @Test
    void fecharAAbaNoLobbyEEntrarDeNovoComOMesmoApelido() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        String idAntigo = bia.id;

        // A aba fecha sem LEAVE; a aba nova não tem o token (sessionStorage é por aba).
        bia.session.close();
        ana.await("ROOM", m -> offline(m, idAntigo));
        Phone novaAba = connect();
        join(novaAba, room, "Bia");

        JsonObject sala = ana.await("ROOM", m -> {
            JsonObject p = playerIn(m, novaAba.id);
            return p != null && p.get("connected").getAsBoolean();
        });
        assertEquals(2, sala.getAsJsonArray("players").size(), "o fantasma da aba fechada não fica no lobby");
        startGame(ana, novaAba);
        novaAba.await("QUESTION");
    }

    @Test
    void hostFechaAAbaNoLobbyEQuemFicouViraHostNaHora() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");

        ana.session.close();
        JsonObject sala = bia.await("ROOM", m -> offline(m, ana.id));
        assertEquals(bia.id, sala.get("hostId").getAsString(), "Bia vira host sem esperar o prazo de reconexão");

        // Ana volta por outra aba: retoma o lugar, mas como jogadora comum.
        Phone novaAba = connect();
        join(novaAba, room, "Ana");
        assertEquals(ana.id, novaAba.id);
        sala = bia.await("ROOM", m -> {
            JsonObject p = playerIn(m, ana.id);
            return p != null && p.get("connected").getAsBoolean();
        });
        assertEquals(bia.id, sala.get("hostId").getAsString(), "o host fica com quem ficou");
        startGame(bia, novaAba);
        novaAba.await("QUESTION");
    }

    @Test
    void hostSaiComDoisJogadoresEQuemSobrouComecaQuandoQuiser() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");

        ana.send("type", "LEAVE");
        JsonObject sala = bia.await("ROOM", m -> m.getAsJsonArray("players").size() == 1);
        assertEquals(bia.id, sala.get("hostId").getAsString());
        assertTrue(playerIn(sala, bia.id).get("isHost").getAsBoolean());

        // Sozinha, Bia pode começar: só precisa apertar pronto.
        bia.send("type", "START");
        bia.awaitError("NOT_READY");
        startGame(bia);
        assertEquals(1, bia.await("QUESTION").get("number").getAsInt());
    }

    @Test
    void jogarSozinhoDoComecoAoFim() throws Exception {
        Phone ana = connect();
        create(ana, "Ana");
        startGame(ana);

        JsonObject q = ana.await("QUESTION");
        String qid = questionId(q);
        int certa = ANSWERS.get(qid);
        int errada = options(q).stream().filter(v -> v != certa).findFirst().orElseThrow();

        // Mesmo sozinha, errar custa a pausa.
        ana.send("type", "ANSWER", "questionId", qid, "value", errada);
        ana.await("WRONG");
        ana.await("LOCKED", m -> m.getAsJsonArray("lockedIds").isEmpty());
        ana.send("type", "ANSWER", "questionId", qid, "value", certa);
        JsonObject reveal = ana.await("REVEAL");
        assertEquals(ana.id, reveal.get("winnerId").getAsString());
        assertEquals(2, ana.await("QUESTION").get("number").getAsInt(), "a partida segue");
    }

    @Test
    void partidaContinuaQuandoOOutroJogadorSai() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        startGame(ana, bia);
        ana.await("QUESTION");

        bia.send("type", "LEAVE");
        JsonObject sala = ana.await("ROOM", m -> m.getAsJsonArray("players").size() == 1);
        assertEquals("PLAYING", sala.get("state").getAsString(), "Ana continua jogando sozinha");
        assertTrue(ana.inbox.stream().noneMatch(m -> m.get("type").getAsString().equals("GAME_OVER")));
    }

    @Test
    void todosPrecisamApertarProntoParaComecar() throws Exception {
        Phone ana = connect();
        Phone bia = connect();
        Phone caio = connect();
        String room = create(ana, "Ana");
        join(bia, room, "Bia");
        join(caio, room, "Caio");

        ana.send("type", "READY", "ready", true);
        bia.send("type", "READY", "ready", true);
        JsonObject sala = caio.await("ROOM", m -> playerIn(m, bia.id).get("ready").getAsBoolean()
                && playerIn(m, ana.id).get("ready").getAsBoolean());
        assertFalse(playerIn(sala, caio.id).get("ready").getAsBoolean(), "todos veem quem falta");

        ana.send("type", "START");
        JsonObject erro = ana.awaitError("NOT_READY");
        assertTrue(erro.get("message").getAsString().contains("Caio"), "diz quem falta");

        // Bia desiste: volta a travar mesmo com Caio pronto.
        bia.send("type", "READY", "ready", false);
        caio.send("type", "READY", "ready", true);
        ana.await("ROOM", m -> playerIn(m, caio.id).get("ready").getAsBoolean()
                && !playerIn(m, bia.id).get("ready").getAsBoolean());
        ana.send("type", "START");
        ana.awaitError("NOT_READY");

        startGame(ana, bia, caio);
        caio.await("QUESTION");

        // Com a partida rolando, pronto não muda mais.
        bia.send("type", "READY", "ready", false);
        bia.awaitError("INVALID_STATE");
    }

    @Test
    void salaQueEsvaziaDeixaDeExistir() throws Exception {
        Phone ana = connect();
        String room = create(ana, "Ana");
        ana.send("type", "LEAVE");
        ana.send("type", "PING");
        ana.await("PONG"); // garante que o LEAVE já foi processado

        Phone bia = connect();
        bia.send("type", "JOIN", "room", room, "nickname", "Bia");
        bia.awaitError("ROOM_NOT_FOUND");
    }

    @Test
    void errosDeRegraVoltamComCodigoEstavel() throws Exception {
        Phone ana = connect();
        Phone bia = connect();

        ana.send("type", "START");
        ana.awaitError("NOT_IN_ROOM");

        ana.send("type", "CREATE", "nickname", "Ana", "level", "impossivel");
        ana.awaitError("INVALID_LEVEL");

        ana.send("type", "CREATE", "nickname", "   ", "level", "normal");
        ana.awaitError("INVALID_NICKNAME");

        bia.send("type", "JOIN", "room", "ZZZZZ", "nickname", "Bia");
        bia.awaitError("ROOM_NOT_FOUND");

        String room = create(ana, "Ana");
        ana.send("type", "START");
        ana.awaitError("NOT_READY"); // sozinha pode jogar, mas precisa apertar pronto

        bia.send("type", "JOIN", "room", room, "nickname", "ana");
        bia.awaitError("NICK_TAKEN");
        join(bia, room, "Bia");

        ana.send("type", "START");
        ana.awaitError("NOT_READY");
        bia.send("type", "START");
        bia.awaitError("NOT_HOST");
        bia.send("type", "REMATCH");
        bia.awaitError("NOT_HOST");
        ana.send("type", "REMATCH");
        ana.awaitError("INVALID_STATE");

        Phone caio = connect();
        caio.send("type", "RESUME", "room", room, "token", "token-falso");
        caio.awaitError("RESUME_FAILED");
    }

    @Test
    void mensagensInvalidasSaoIgnoradasSemDerrubarAConexao() throws Exception {
        Phone ana = connect();
        ana.sendRaw("isto não é json");
        ana.sendRaw("[1, 2, 3]");
        ana.send("type", "DESCONHECIDO");
        ana.sendRaw("{\"type\":\"PING\",\"lixo\":\"" + "x".repeat(5000) + "\"}"); // acima do limite: ignorada
        ana.send("type", "ping"); // tipo aceita minúsculas
        ana.await("PONG");
        assertTrue(ana.session.isOpen());

        Thread.sleep(200);
        assertTrue(ana.inbox.isEmpty(), "só um PONG: o ping grande demais foi descartado");
    }
}
