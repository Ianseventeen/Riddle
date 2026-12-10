package com.riddles.riddles_backend;

import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Garante que as matrizes são fáceis de identificar:
 * <ul>
 *   <li>a lacuna é sempre o último quadrado;</li>
 *   <li>a resposta sai de uma regra simples aplicada às LINHAS (o enunciado promete isso);</li>
 *   <li>nenhuma outra regra simples (por linha, por coluna ou lendo em ordem) que caiba nos
 *       exemplos leva a uma das alternativas erradas.</li>
 * </ul>
 * O catálogo abaixo reúne as regras que um jogador costuma tentar. Ao criar uma matriz nova,
 * se este teste reclamar, mude os números até sobrar uma única leitura possível.
 */
class MatrizClarezaTest {

    /** Regra para três números (a, b, c) de uma linha ou coluna. */
    interface Trio { boolean ok(long a, long b, long c); }

    private static final Map<String, Trio> TRIO = new LinkedHashMap<>();
    static {
        TRIO.put("a+b", (a, b, c) -> c == a + b);
        TRIO.put("a-b", (a, b, c) -> c == a - b);
        TRIO.put("b-a", (a, b, c) -> c == b - a);
        TRIO.put("a×b", (a, b, c) -> c == a * b);
        TRIO.put("a÷b", (a, b, c) -> b != 0 && c * b == a);
        TRIO.put("b÷a", (a, b, c) -> a != 0 && c * a == b);
        TRIO.put("média", (a, b, c) -> 2 * c == a + b);
        TRIO.put("2a+b", (a, b, c) -> c == 2 * a + b);
        TRIO.put("a+2b", (a, b, c) -> c == a + 2 * b);
        TRIO.put("2(a+b)", (a, b, c) -> c == 2 * (a + b));
        TRIO.put("a×b+a", (a, b, c) -> c == a * b + a);
        TRIO.put("a×b+b", (a, b, c) -> c == a * b + b);
        TRIO.put("a×b-a", (a, b, c) -> c == a * b - a);
        TRIO.put("a×b-b", (a, b, c) -> c == a * b - b);
        TRIO.put("a×b+1", (a, b, c) -> c == a * b + 1);
        TRIO.put("a×b-1", (a, b, c) -> c == a * b - 1);
        TRIO.put("a+b+1", (a, b, c) -> c == a + b + 1);
        TRIO.put("a+b-1", (a, b, c) -> c == a + b - 1);
        TRIO.put("a²+b", (a, b, c) -> c == a * a + b);
        TRIO.put("a+b²", (a, b, c) -> c == a + b * b);
        TRIO.put("a²-b", (a, b, c) -> c == a * a - b);
        TRIO.put("a²+b²", (a, b, c) -> c == a * a + b * b);
        TRIO.put("(a+b)²", (a, b, c) -> c == (a + b) * (a + b));
        TRIO.put("(a-b)²", (a, b, c) -> c == (a - b) * (a - b));
        TRIO.put("a²-b²", (a, b, c) -> c == a * a - b * b);
        TRIO.put("aᵇ", (a, b, c) -> b >= 0 && b < 20 && c == pow(a, b));
        TRIO.put("bᵃ", (a, b, c) -> a >= 0 && a < 20 && c == pow(b, a));
        TRIO.put("2ᵃ+b", (a, b, c) -> a >= 0 && a < 30 && c == pow(2, a) + b);
        TRIO.put("√(ab)", (a, b, c) -> c >= 0 && c * c == a * b);
        TRIO.put("mmc", (a, b, c) -> a > 0 && b > 0 && c == a / gcd(a, b) * b);
        TRIO.put("mdc", (a, b, c) -> (a != 0 || b != 0) && c == gcd(a, b));
        TRIO.put("ab-(a+b)", (a, b, c) -> c == a * b - (a + b));
        TRIO.put("ab+a+b", (a, b, c) -> c == a * b + a + b);
        TRIO.put("ab²", (a, b, c) -> c == a * b * b);
        TRIO.put("a²b", (a, b, c) -> c == a * a * b);
        TRIO.put("a³-b", (a, b, c) -> c == a * a * a - b);
        TRIO.put("3a", (a, b, c) -> c == 3 * a);
        TRIO.put("ab÷2", (a, b, c) -> 2 * c == a * b);
        TRIO.put("resto", (a, b, c) -> b > 0 && a >= 0 && c == a % b);
        TRIO.put("juntar", (a, b, c) -> a >= 0 && b >= 0 && c == Long.parseLong(a + "" + b));
        TRIO.put("juntar ao contrário", (a, b, c) -> a >= 0 && b >= 0 && c == Long.parseLong(b + "" + a));
        TRIO.put("PA", (a, b, c) -> b - a == c - b);
        TRIO.put("PG", (a, b, c) -> a != 0 && b * b == a * c);
        TRIO.put("x,x²,x³", (a, b, c) -> b == a * a && c == a * a * a);
        TRIO.put("espelho", (a, b, c) -> a == c);
    }

    /** Regras com uma constante descoberta nos exemplos (vale para as três trincas). */
    private static final Map<String, Predicate<long[][]>> CONSTANTE = new LinkedHashMap<>();
    static {
        CONSTANTE.put("soma igual", t -> all(t, r -> r[0] + r[1] + r[2] == t[0][0] + t[0][1] + t[0][2]));
        CONSTANTE.put("produto igual", t -> all(t, r -> r[0] * r[1] * r[2] == t[0][0] * t[0][1] * t[0][2]));
        CONSTANTE.put("c=a+k", t -> all(t, r -> r[2] - r[0] == t[0][2] - t[0][0]));
        CONSTANTE.put("c=b+k", t -> all(t, r -> r[2] - r[1] == t[0][2] - t[0][1]));
        CONSTANTE.put("c=a×k", t -> all(t, r -> r[0] != 0 && r[2] * t[0][0] == t[0][2] * r[0]));
        CONSTANTE.put("c=a+b+k", t -> all(t, r -> r[2] - r[0] - r[1] == t[0][2] - t[0][0] - t[0][1]));
        CONSTANTE.put("c=a×b+k", t -> all(t, r -> r[2] - r[0] * r[1] == t[0][2] - t[0][0] * t[0][1]));
        CONSTANTE.put("c=k(a+b)", t -> all(t, r -> r[2] * (t[0][0] + t[0][1]) == t[0][2] * (r[0] + r[1])));
        CONSTANTE.put("passo igual", t -> all(t, r -> r[1] - r[0] == t[0][1] - t[0][0] && r[2] - r[1] == t[0][1] - t[0][0]));
    }

    /** Leitura em ordem dos 9 números. */
    private static final Map<String, Predicate<long[]>> ORDEM = new LinkedHashMap<>();
    static {
        ORDEM.put("PA", s -> IntStream.range(2, s.length).allMatch(i -> s[i] - s[i - 1] == s[1] - s[0]));
        ORDEM.put("PG", s -> s[0] != 0 && IntStream.range(1, s.length).allMatch(i -> s[i] * s[0] == s[i - 1] * s[1]));
        ORDEM.put("Fibonacci", s -> IntStream.range(2, s.length).allMatch(i -> s[i] == s[i - 1] + s[i - 2]));
        ORDEM.put("triangulares", s -> IntStream.range(1, s.length).allMatch(i -> s[i] - s[i - 1] == s[1] - s[0] + (i - 1)));
        ORDEM.put("primos seguidos", s -> IntStream.range(0, s.length).allMatch(i -> isPrime(s[i]) && (i == 0 || nextPrime(s[i - 1]) == s[i])));
    }

    record Hipotese(String nome, boolean porLinha, Predicate<long[][]> teste) {}

    private static List<Hipotese> hipoteses() {
        List<Hipotese> hs = new ArrayList<>();
        TRIO.forEach((nome, f) -> {
            hs.add(new Hipotese("linhas " + nome, true, g -> all(g, r -> f.ok(r[0], r[1], r[2]))));
            hs.add(new Hipotese("colunas " + nome, false, g -> all(colunas(g), r -> f.ok(r[0], r[1], r[2]))));
        });
        CONSTANTE.forEach((nome, f) -> {
            hs.add(new Hipotese("linhas " + nome, true, f));
            hs.add(new Hipotese("colunas " + nome, false, g -> f.test(colunas(g))));
        });
        ORDEM.forEach((nome, f) -> hs.add(new Hipotese("em ordem " + nome, false, g -> f.test(flat(g)))));
        return hs;
    }

    /** Valor que a hipótese prevê para a lacuna, se ela prevê exatamente um. */
    private static OptionalLong prever(Hipotese h, long[][] grid, int bi, int bj) {
        Long achado = null;
        for (long v = -100; v <= 5000; v++) {
            grid[bi][bj] = v;
            if (h.teste().test(grid)) {
                if (achado != null) return OptionalLong.empty();
                achado = v;
            }
        }
        return achado == null ? OptionalLong.empty() : OptionalLong.of(achado);
    }

    @Test
    void matrizesTemUmaUnicaLeituraPelasLinhas() {
        QuestionBank bank = QuestionBank.loadDefault();
        List<Hipotese> hs = hipoteses();
        List<String> problemas = new ArrayList<>();
        int matrizes = 0;
        for (Level level : Level.values()) {
            for (Question q : bank.forLevel(level)) {
                if (!"matriz".equals(q.category)) continue;
                matrizes++;
                long[][] g = new long[3][3];
                int bi = -1, bj = -1;
                for (int i = 0; i < 3; i++) {
                    for (int j = 0; j < 3; j++) {
                        if (q.grid[i][j] == null) { bi = i; bj = j; } else g[i][j] = q.grid[i][j];
                    }
                }
                if (bi != 2 || bj != 2) {
                    problemas.add(q.id + ": a lacuna precisa ser o último quadrado");
                    continue;
                }

                Set<Long> opcoes = new HashSet<>();
                for (int o : q.options) opcoes.add((long) o);
                boolean temRegraPorLinha = false;
                for (Hipotese h : hs) {
                    OptionalLong v = prever(h, g, bi, bj);
                    if (v.isEmpty()) continue;
                    if (v.getAsLong() == q.answer && h.porLinha()) temRegraPorLinha = true;
                    if (v.getAsLong() != q.answer && opcoes.contains(v.getAsLong())) {
                        problemas.add(q.id + ": a regra \"" + h.nome() + "\" também cabe nos exemplos e leva à alternativa errada " + v.getAsLong());
                    }
                }
                if (!temRegraPorLinha) problemas.add(q.id + ": nenhuma regra simples por linha chega à resposta " + q.answer);
            }
        }
        assertTrue(matrizes >= 40, "esperava ao menos 40 matrizes, achei " + matrizes);
        assertTrue(problemas.isEmpty(), "Matrizes difíceis de identificar:\n" + String.join("\n", problemas));
    }

    @Test
    void verificadorPegaMatrizAmbigua() {
        // As linhas 2,4,6 e 5,10,15 servem tanto para "sobe sempre igual" (13) quanto para "a + b" (17).
        long[][] g = {{2, 4, 6}, {5, 10, 15}, {7, 10, 0}};
        Set<Long> previstos = new HashSet<>();
        for (Hipotese h : hipoteses()) prever(h, g, 2, 2).ifPresent(previstos::add);
        assertTrue(previstos.containsAll(List.of(13L, 17L)), "as duas leituras aparecem: " + previstos);
    }

    // ------------------------------------------------------------------ utilitários

    private static boolean all(long[][] trincas, Predicate<long[]> p) {
        for (long[] t : trincas) if (!p.test(t)) return false;
        return true;
    }

    private static long[][] colunas(long[][] g) {
        long[][] c = new long[3][3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) c[j][i] = g[i][j];
        return c;
    }

    private static long[] flat(long[][] g) {
        long[] s = new long[9];
        for (int i = 0; i < 9; i++) s[i] = g[i / 3][i % 3];
        return s;
    }

    private static long pow(long base, long exp) {
        long r = 1;
        for (int i = 0; i < exp; i++) {
            r *= base;
            if (Math.abs(r) > 1_000_000) return Long.MIN_VALUE;
        }
        return r;
    }

    private static long gcd(long a, long b) {
        a = Math.abs(a);
        b = Math.abs(b);
        while (b != 0) { long t = a % b; a = b; b = t; }
        return a;
    }

    private static boolean isPrime(long n) {
        if (n < 2) return false;
        for (long i = 2; i * i <= n; i++) if (n % i == 0) return false;
        return true;
    }

    private static long nextPrime(long n) {
        long p = n + 1;
        while (!isPrime(p)) p++;
        return p;
    }
}
