package com.riddles.riddles_backend.websocket;

import com.riddles.riddles_backend.Level;
import com.riddles.riddles_backend.Player;
import com.riddles.riddles_backend.Question;
import com.riddles.riddles_backend.QuestionBank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class GameRoomTest {

    /** Relógio manual: o tempo só anda quando o teste chama {@link #advance}. */
    static class FakeScheduler implements GameRoom.Scheduler {
        record Task(long at, Runnable run, boolean[] cancelled) {}
        long now = 1_000_000;
        final List<Task> tasks = new ArrayList<>();

        @Override public long now() { return now; }

        @Override public Runnable schedule(Runnable task, long delayMs) {
            boolean[] cancelled = {false};
            tasks.add(new Task(now + delayMs, task, cancelled));
            return () -> cancelled[0] = true;
        }

        void advance(long ms) {
            long target = now + ms;
            while (true) {
                Task next = tasks.stream()
                        .filter(t -> !t.cancelled()[0] && t.at() <= target)
                        .min(Comparator.comparingLong(Task::at)).orElse(null);
                if (next == null) break;
                tasks.remove(next);
                now = next.at();
                next.run().run();
            }
            now = target;
        }
    }

    /** Guarda tudo o que a sala enviou para cada jogador. */
    static class Recorder implements GameRoom.Listener {
        final Map<Player, List<Map<String, Object>>> inbox = new HashMap<>();
        boolean empty;

        @Override public void send(Player to, Map<String, Object> message) {
            inbox.computeIfAbsent(to, k -> new ArrayList<>()).add(new LinkedHashMap<>(message));
        }

        @Override public void roomEmpty(GameRoom room) { empty = true; }

        List<Map<String, Object>> of(Player p, String type) {
            return inbox.getOrDefault(p, List.of()).stream().filter(m -> type.equals(m.get("type"))).toList();
        }

        Map<String, Object> last(Player p, String type) {
            List<Map<String, Object>> list = of(p, type);
            return list.isEmpty() ? null : list.get(list.size() - 1);
        }
    }

    FakeScheduler clock;
    Recorder out;
    GameRoom room;

    static Question question(String id, int answer, int... options) {
        Question q = new Question();
        q.id = id;
        q.category = "padrao";
        q.level = "normal";
        q.sequence = new Integer[]{1, 2, 3, null};
        q.options = options;
        q.answer = answer;
        q.rule = "regra " + id;
        return q;
    }

    @BeforeEach
    void setUp() {
        clock = new FakeScheduler();
        out = new Recorder();
        List<Question> qs = new ArrayList<>();
        for (int i = 1; i <= 5; i++) qs.add(question("Q" + i, 4, 4, 5, 6, 7));
        room = new GameRoom("ABCDE", Level.NORMAL, qs, out, clock, new Random(42));
    }

    Player join(String nick) throws Exception {
        return room.join(nick, null);
    }

    /** Todos os conectados apertam "Estou pronto" e o host começa. */
    void start(Player host) throws Exception {
        for (Player p : room.players()) {
            if (p.connected) room.setReady(p, true);
        }
        room.start(host);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> playerView(Map<String, Object> roomMsg, String id) {
        for (Map<String, Object> p : (List<Map<String, Object>>) roomMsg.get("players")) {
            if (id.equals(p.get("id"))) return p;
        }
        return null;
    }

    String currentId() {
        return room.currentQuestion().id;
    }

    // ------------------------------------------------------------------ lobby

    @Test
    void primeiroJogadorViraHostERecebeToken() throws Exception {
        Player a = join("Ana");
        assertEquals(a.id, room.hostId());
        Map<String, Object> joined = out.last(a, "JOINED");
        assertEquals("ABCDE", joined.get("roomCode"));
        assertEquals(a.token, joined.get("token"));
        assertNotNull(out.last(a, "ROOM"));
    }

    @Test
    void aceitaDezJogadoresERecusaODecimoPrimeiro() throws Exception {
        for (int i = 1; i <= 10; i++) join("J" + i);
        GameRoom.GameException e = assertThrows(GameRoom.GameException.class, () -> join("J11"));
        assertEquals("ROOM_FULL", e.code);
        Set<Integer> colors = new HashSet<>();
        room.players().forEach(p -> colors.add(p.color));
        assertEquals(10, colors.size(), "cada jogador tem uma cor diferente");
    }

    @Test
    void recusaApelidoRepetidoVazioOuLongo() throws Exception {
        join("Ana");
        assertEquals("NICK_TAKEN", assertThrows(GameRoom.GameException.class, () -> join("  ana ")).code);
        assertEquals("INVALID_NICKNAME", assertThrows(GameRoom.GameException.class, () -> join("   ")).code);
        assertEquals("INVALID_NICKNAME", assertThrows(GameRoom.GameException.class, () -> join("x".repeat(17))).code);
    }

    @Test
    void soOHostComeca() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        assertEquals("NOT_HOST", assertThrows(GameRoom.GameException.class, () -> room.start(b)).code);
        start(a);
        assertEquals(GameRoom.State.PLAYING, room.state());
    }

    @Test
    void ninguemEntraDepoisQueAPartidaComeca() throws Exception {
        Player a = join("Ana");
        join("Bia");
        start(a);
        assertEquals("GAME_IN_PROGRESS", assertThrows(GameRoom.GameException.class, () -> join("Caio")).code);
    }

    // ------------------------------------------------------------------ pergunta

    @Test
    void perguntaNaoRevelaRespostaNemRegra() throws Exception {
        Player a = join("Ana");
        join("Bia");
        start(a);
        @SuppressWarnings("unchecked")
        Map<String, Object> q = (Map<String, Object>) out.last(a, "QUESTION").get("question");
        assertFalse(q.containsKey("answer"));
        assertFalse(q.containsKey("rule"));
        assertEquals(4, ((List<?>) q.get("options")).size());
        assertEquals(clock.now() + 60_000, out.last(a, "QUESTION").get("endsAt"));
    }

    @Test
    void primeiroAcertoLevaOPontoERevela() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.answer(b, currentId(), 4);

        assertEquals(1, b.score);
        assertEquals(GameRoom.State.REVEAL, room.state());
        Map<String, Object> reveal = out.last(a, "REVEAL");
        assertEquals(b.id, reveal.get("winnerId"));
        assertEquals(4, reveal.get("answer"));
        assertNotNull(reveal.get("rule"));

        // Uma resposta que chega depois do acerto é ignorada.
        room.answer(a, (String) reveal.get("questionId"), 4);
        assertEquals(0, a.score);

        clock.advance(GameRoom.REVEAL_MS);
        assertEquals(GameRoom.State.PLAYING, room.state());
        assertEquals(2, out.last(a, "QUESTION").get("number"));
    }

    @Test
    void quemErraEsperaUmaPausaEDepoisTentaDeNovo() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        join("Caio");
        start(a);
        String q = currentId();
        room.answer(a, q, 5);

        assertEquals(GameRoom.COOLDOWN_MS, out.last(a, "WRONG").get("cooldownMs"));
        assertEquals(List.of(a.id), out.last(b, "LOCKED").get("lockedIds"));
        assertEquals("LOCKED", assertThrows(GameRoom.GameException.class, () -> room.answer(a, q, 4)).code);
        assertEquals(GameRoom.State.PLAYING, room.state(), "os outros ainda podem responder");

        clock.advance(GameRoom.COOLDOWN_MS);
        assertEquals(List.of(), out.last(b, "LOCKED").get("lockedIds"), "todos veem que a pausa acabou");
        room.answer(a, q, 4);
        assertEquals(1, a.score, "depois da pausa, pode acertar");
    }

    @Test
    void seTodosErraremAPerguntaContinua() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.answer(a, currentId(), 5);
        room.answer(b, currentId(), 6);

        assertEquals(GameRoom.State.PLAYING, room.state());
        clock.advance(GameRoom.COOLDOWN_MS);
        room.answer(b, currentId(), 4);
        assertEquals(b.id, out.last(a, "REVEAL").get("winnerId"));
    }

    @Test
    void pausaDeUmaPerguntaNaoVazaParaAProxima() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.answer(a, currentId(), 5);
        room.answer(b, currentId(), 4);
        int avisos = out.of(b, "LOCKED").size();

        clock.advance(GameRoom.REVEAL_MS);
        assertEquals(avisos, out.of(b, "LOCKED").size(), "pausa que termina na revelação não gera aviso");
        room.answer(a, currentId(), 4);
        assertEquals(1, a.score, "na pergunta nova, quem errou antes já pode responder");
    }

    @Test
    void alternativaForaDasOpcoesERecusada() throws Exception {
        Player a = join("Ana");
        join("Bia");
        start(a);
        assertEquals("INVALID_OPTION", assertThrows(GameRoom.GameException.class, () -> room.answer(a, currentId(), 999)).code);
    }

    @Test
    void perguntasNaoSeRepetemAteOBancoAcabar() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            assertTrue(seen.add(currentId()), "repetiu " + currentId());
            room.answer(b, currentId(), 4);
            clock.advance(GameRoom.REVEAL_MS);
        }
        assertEquals(6, out.last(a, "QUESTION").get("number"), "depois de esgotar, o banco é reembaralhado");
    }

    // ------------------------------------------------------------------ tempo e fim

    @Test
    void tempoGlobalEncerraAPartidaComRanking() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.answer(b, currentId(), 4);
        clock.advance(60_000);

        assertEquals(GameRoom.State.FINISHED, room.state());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ranking = (List<Map<String, Object>>) out.last(a, "GAME_OVER").get("ranking");
        assertEquals(b.id, ranking.get(0).get("id"));
        assertEquals(1, ranking.get(0).get("position"));
        assertEquals(2, ranking.get(1).get("position"));
    }

    @Test
    void universitarioDura90Segundos() throws Exception {
        GameRoom uni = new GameRoom("UNIV1", Level.UNIVERSITARIO, List.of(question("U1", 4, 4, 5, 6, 7)), out, clock, new Random(1));
        Player a = uni.join("Ana", null);
        Player b = uni.join("Bia", null);
        uni.setReady(a, true);
        uni.setReady(b, true);
        uni.start(a);
        clock.advance(60_000);
        assertEquals(GameRoom.State.PLAYING, uni.state());
        clock.advance(30_000);
        assertEquals(GameRoom.State.FINISHED, uni.state());
    }

    @Test
    void empateDividePosicao() throws Exception {
        Player a = join("Ana");
        join("Bia");
        start(a);
        clock.advance(60_000);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ranking = (List<Map<String, Object>>) out.last(a, "GAME_OVER").get("ranking");
        assertEquals(1, ranking.get(0).get("position"));
        assertEquals(1, ranking.get(1).get("position"));
    }

    @Test
    void revancheVoltaAoLobbyComPlacarZerado() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.answer(b, currentId(), 4);
        clock.advance(60_000);
        assertEquals("NOT_HOST", assertThrows(GameRoom.GameException.class, () -> room.rematch(b)).code);
        room.rematch(a);
        assertEquals(GameRoom.State.LOBBY, room.state());
        assertEquals(0, b.score);
        start(a);
        assertEquals(GameRoom.State.PLAYING, room.state());
    }

    @Test
    void tarefaDaPartidaAnteriorNaoAfetaARevanche() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        clock.advance(59_000);
        room.answer(b, currentId(), 5); // erro no fim: a pausa de 2 s fica agendada
        clock.advance(1_000);
        assertEquals(GameRoom.State.FINISHED, room.state());

        room.rematch(a);
        start(a);
        int avisos = out.of(a, "LOCKED").size();
        clock.advance(GameRoom.COOLDOWN_MS);
        assertEquals(avisos, out.of(a, "LOCKED").size(), "a pausa da partida anterior é ignorada");
        room.answer(b, currentId(), 4);
        assertEquals(1, b.score, "Bia joga normalmente na revanche");
        clock.advance(55_000);
        assertEquals(GameRoom.State.PLAYING, room.state(), "o tempo da revanche conta do zero");
    }

    // ------------------------------------------------------------------ saídas e reconexão

    @Test
    void hostQueSaiPassaOHostParaOProximo() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.leave(a);
        assertEquals(b.id, room.hostId());
        assertEquals(b.id, out.last(b, "ROOM").get("hostId"));
    }

    @Test
    void partidaSegueSeSobrarUmJogador() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.leave(b);
        assertEquals(GameRoom.State.PLAYING, room.state(), "quem ficou continua jogando sozinho");
        room.answer(a, currentId(), 4);
        assertEquals(1, a.score);
    }

    @Test
    void daParaJogarSozinhoDoComecoAoFim() throws Exception {
        Player a = join("Ana");
        assertEquals("NOT_READY", assertThrows(GameRoom.GameException.class, () -> room.start(a)).code,
                "sozinho também precisa apertar pronto");
        room.setReady(a, true);
        room.start(a);
        assertEquals(GameRoom.State.PLAYING, room.state());

        room.answer(a, currentId(), 5);
        clock.advance(GameRoom.COOLDOWN_MS);
        room.answer(a, currentId(), 4);
        assertEquals(1, a.score);
        clock.advance(GameRoom.REVEAL_MS);
        assertEquals(GameRoom.State.PLAYING, room.state(), "vem a próxima pergunta");

        clock.advance(60_000);
        assertEquals(GameRoom.State.FINISHED, room.state());
        assertNotNull(out.last(a, "GAME_OVER"));
        room.rematch(a);
        assertEquals(GameRoom.State.LOBBY, room.state());
    }

    @Test
    void partidaSegueSeSobraremDoisOuMais() throws Exception {
        Player a = join("Ana");
        join("Bia");
        Player c = join("Caio");
        start(a);
        room.leave(c);
        assertEquals(GameRoom.State.PLAYING, room.state());
    }

    @Test
    void salaVaziaAvisaParaSerDescartada() throws Exception {
        Player a = join("Ana");
        room.leave(a);
        assertTrue(out.empty);
        assertTrue(room.isEmpty());
    }

    @Test
    void desconectadoVoltaComTokenEReceberAPerguntaAtual() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.disconnected(b);
        assertFalse(b.connected);

        clock.advance(10_000);
        Player back = room.resume(b.token, null);
        assertSame(b, back);
        assertTrue(b.connected);
        assertEquals(Boolean.TRUE, out.last(b, "JOINED").get("resumed"));
        assertEquals(currentId(), ((Map<?, ?>) out.last(b, "QUESTION").get("question")).get("id"));

        clock.advance(GameRoom.RECONNECT_GRACE_MS);
        assertTrue(room.players().contains(b), "a remoção agendada foi cancelada");
    }

    @Test
    void desconectadoQueNaoVoltaSaiDaSala() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.disconnected(b);
        clock.advance(GameRoom.RECONNECT_GRACE_MS);
        assertFalse(room.players().contains(b));
    }

    @Test
    void peekReconheceOTokenSemReconectar() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.disconnected(b);
        assertSame(b, room.peek(b.token));
        assertFalse(b.connected, "só conferir não reconecta");
        assertNull(room.peek("outro"));
        assertNull(room.peek(null));
    }

    @Test
    void voltaNoMeioDaPartidaComOutroApelidoEMantemOsPontos() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        room.answer(b, currentId(), 4);
        clock.advance(GameRoom.REVEAL_MS);
        room.disconnected(b);
        int perguntas = out.of(b, "QUESTION").size();

        Player volta = room.resume(b.token, null, "  Bia   Nova ");
        assertSame(b, volta);
        assertEquals("Bia Nova", volta.nickname);
        assertEquals(1, volta.score, "os pontos continuam");
        assertTrue(volta.connected);
        assertEquals(perguntas + 1, out.of(volta, "QUESTION").size(), "recebe a pergunta atual de novo");
        Map<String, Object> sala = out.last(a, "ROOM");
        assertTrue(sala.toString().contains("Bia Nova"), "os outros veem o apelido novo");
    }

    @Test
    void voltarComOMesmoApelidoEmOutraCaixaAceita() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.disconnected(b);
        assertEquals("BIA", room.resume(b.token, null, "BIA").nickname);
    }

    @Test
    void apelidoNovoRepetidoOuVazioERecusadoSemReconectar() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.disconnected(b);

        assertEquals("NICK_TAKEN", assertThrows(GameRoom.GameException.class, () -> room.resume(b.token, null, "ana")).code);
        assertEquals("INVALID_NICKNAME", assertThrows(GameRoom.GameException.class,
                () -> room.resume(b.token, null, "x".repeat(GameRoom.MAX_NICKNAME_LENGTH + 1))).code);
        assertFalse(b.connected, "recusou: nada mudou");
        assertEquals("Bia", b.nickname);

        assertEquals("Bia", room.resume(b.token, null, "   ").nickname, "apelido em branco mantém o atual");
    }

    @Test
    void lugarFicaGuardadoPorDoisMinutos() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.disconnected(b);
        clock.advance(GameRoom.RECONNECT_GRACE_MS - 1);
        assertNotNull(room.resume(b.token, null));
        assertEquals(120_000, GameRoom.RECONNECT_GRACE_MS);
    }

    @Test
    void quemFechaAAbaNoLobbyEntraDeNovoComOMesmoApelido() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.disconnected(b);

        Player volta = join("bia");
        assertEquals(2, room.players().size(), "não sobra fantasma na sala");
        assertEquals(b.id, volta.id, "retoma o mesmo lugar");
        assertEquals(b.color, volta.color);
        assertTrue(volta.connected);
        assertNotEquals(b.token, volta.token);
        assertNull(room.resume(b.token, null), "o token da aba fechada deixa de valer");

        clock.advance(GameRoom.RECONNECT_GRACE_MS);
        assertTrue(room.players().contains(volta), "o prazo de reconexão antigo não tira quem voltou");
    }

    // ------------------------------------------------------------------ host que sai

    @Test
    void hostQueSaiComDoisJogadoresPassaOHostParaQuemFicou() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.leave(a);
        assertEquals(b.id, room.hostId());
        assertEquals(Boolean.TRUE, playerView(out.last(b, "ROOM"), b.id).get("isHost"), "Bia é avisada que virou host");
    }

    @Test
    void hostQueFechaAAbaPassaOHostNaHoraSemEsperarOPrazo() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        Player c = join("Caio");
        room.disconnected(a);
        assertEquals(b.id, room.hostId(), "não espera os 2 minutos de reconexão");

        // Quem ficou começa sem depender de quem saiu (desconectado não precisa estar pronto).
        room.setReady(b, true);
        room.setReady(c, true);
        room.start(b);
        assertEquals(GameRoom.State.PLAYING, room.state());
    }

    @Test
    void hostQueVoltaEntraComoJogadorComum() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.disconnected(a);
        Player volta = join("Ana");
        assertEquals(b.id, room.hostId(), "o host continua com quem ficou");
        assertEquals("NOT_HOST", assertThrows(GameRoom.GameException.class, () -> room.start(volta)).code);
        assertEquals(volta.id, room.resume(volta.token, null).id);
        assertEquals(b.id, room.hostId());
    }

    @Test
    void hostDesconectadoNoResultadoPassaOJogarDeNovo() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        join("Caio");
        start(a);
        clock.advance(60_000);
        room.disconnected(a);
        assertEquals(b.id, room.hostId());
        room.rematch(b);
        assertEquals(GameRoom.State.LOBBY, room.state());
    }

    @Test
    void seTodosCaemOHostVaiParaQuemVoltarPrimeiro() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.disconnected(a);
        room.disconnected(b);
        room.resume(b.token, null);
        assertEquals(b.id, room.hostId());
    }

    @Test
    void quemSobraSozinhoViraHostEPodeComecarSozinho() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.leave(a);
        room.setReady(b, true);
        room.start(b);
        assertEquals(GameRoom.State.PLAYING, room.state());
    }

    @Test
    void hostQueCaiDeixaQuemFicouJogarSozinho() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.disconnected(a);
        room.setReady(b, true);
        room.start(b);
        assertEquals(GameRoom.State.PLAYING, room.state(), "Ana, desconectada, não trava");
    }

    // ------------------------------------------------------------------ pronto

    @Test
    void partidaSoComecaComTodosProntos() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        Player c = join("Caio");
        assertFalse(a.ready, "ninguém entra pronto");

        room.setReady(a, true);
        GameRoom.GameException e = assertThrows(GameRoom.GameException.class, () -> room.start(a));
        assertEquals("NOT_READY", e.code);
        assertTrue(e.getMessage().contains("Bia") && e.getMessage().contains("Caio"), "diz quem falta: " + e.getMessage());

        room.setReady(b, true);
        room.setReady(c, true);
        room.start(a);
        assertEquals(GameRoom.State.PLAYING, room.state());
    }

    @Test
    void hostTambemPrecisaFicarPronto() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.setReady(b, true);
        assertEquals("NOT_READY", assertThrows(GameRoom.GameException.class, () -> room.start(a)).code);
    }

    @Test
    void desmarcarProntoVoltaATravar() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.setReady(a, true);
        room.setReady(b, true);
        room.setReady(b, false);
        assertEquals("NOT_READY", assertThrows(GameRoom.GameException.class, () -> room.start(a)).code);
    }

    @Test
    void prontoApareceParaTodosNaSala() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        int antes = out.of(a, "ROOM").size();
        room.setReady(b, true);
        assertEquals(Boolean.TRUE, playerView(out.last(a, "ROOM"), b.id).get("ready"));
        room.setReady(b, true);
        assertEquals(antes + 1, out.of(a, "ROOM").size(), "repetir o mesmo valor não gera aviso");
    }

    @Test
    void quemEntraDepoisChegaNaoPronto() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        room.setReady(a, true);
        room.setReady(b, true);
        join("Caio");
        assertEquals("NOT_READY", assertThrows(GameRoom.GameException.class, () -> room.start(a)).code);
    }

    @Test
    void prontoContinuaDepoisDeReconectar() throws Exception {
        join("Ana");
        Player b = join("Bia");
        room.setReady(b, true);
        room.disconnected(b);
        assertTrue(room.resume(b.token, null).ready);
    }

    @Test
    void naoDaParaMudarProntoComAPartidaRolando() throws Exception {
        Player a = join("Ana");
        join("Bia");
        start(a);
        assertEquals("INVALID_STATE", assertThrows(GameRoom.GameException.class, () -> room.setReady(a, false)).code);
    }

    @Test
    void jogarDeNovoExigeTodosProntosDeNovo() throws Exception {
        Player a = join("Ana");
        Player b = join("Bia");
        start(a);
        clock.advance(60_000);
        room.rematch(a);
        assertFalse(a.ready);
        assertFalse(b.ready);
        assertEquals("NOT_READY", assertThrows(GameRoom.GameException.class, () -> room.start(a)).code);
    }

    @Test
    void hostSozinhoFechaAAbaEVoltaSemPerderASala() throws Exception {
        Player a = join("Ana");
        room.disconnected(a);
        Player volta = join("Ana");
        assertEquals(List.of(volta), room.players());
        clock.advance(GameRoom.RECONNECT_GRACE_MS);
        assertFalse(out.empty, "a sala não é descartada");
    }

    @Test
    void apelidoDeQuemEstaConectadoContinuaOcupado() throws Exception {
        join("Ana");
        assertEquals("NICK_TAKEN", assertThrows(GameRoom.GameException.class, () -> join("ANA")).code);
    }

    @Test
    void salaCheiaAceitaQuemVoltaParaOProprioLugar() throws Exception {
        Player ultimo = null;
        for (int i = 1; i <= GameRoom.MAX_PLAYERS; i++) ultimo = join("J" + i);
        room.disconnected(ultimo);
        assertEquals("ROOM_FULL", assertThrows(GameRoom.GameException.class, () -> join("Outro")).code);
        assertEquals(ultimo.id, join(ultimo.nickname).id);
    }

    @Test
    void tokenInvalidoNaoReconecta() throws Exception {
        join("Ana");
        assertNull(room.resume("token-falso", null));
    }

    // ------------------------------------------------------------------ banco real

    @Test
    void bancoRealTemQuarentaQuestoesPorNivel() {
        QuestionBank bank = QuestionBank.loadDefault();
        assertEquals(40, bank.forLevel(Level.NORMAL).size());
        assertEquals(40, bank.forLevel(Level.UNIVERSITARIO).size());
    }
}
