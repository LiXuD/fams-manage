import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/**
 * JDK 21 source-only inventory for FAMS. Run from the root with java tools/quality/MethodAudit.java.
 * Parses the handwritten sources without annotation processing or a dependency classpath.
 * Counts are review prompts. Duplicate groups use exact javac body text within a source set.
 */
public final class MethodAudit {
    private static final int MIN_BODY_CHARS = 150;
    private static final Pattern COLLECTION = Pattern.compile(
            "\\b(?:List|Set|Collection|Map|Queue|Stream|Iterable|ArrayList|HashMap|Deque|SortedSet)\\s*<");

    private MethodAudit() { }

    public static void main(String[] args) throws IOException {
        Path root = args.length == 0 ? Path.of(".") : Path.of(args[0]);
        System.out.println("source,file,start,end,method,parameters,lines,decisions,calls,"
                + "empty_catches,null_collection_returns,duplicate_group");
        inspect(root, "main");
        inspect(root, "test");
    }

    private static void inspect(Path root, String source) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var groups = new LinkedHashMap<String, Integer>();
        var counts = new HashMap<Integer, Integer>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8);
                var paths = Files.walk(root.resolve("backend/src/" + source + "/java"))) {
            var inputs = paths.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, List.of("-proc:none"),
                    null, files.getJavaFileObjectsFromPaths(inputs));
            var positions = Trees.instance(task).getSourcePositions();
            var rows = new ArrayList<Row>();
            for (var unit : task.parse()) {
                Path file = root.relativize(Path.of(unit.getSourceFile().getName()));
                new Inventory(file, unit, positions, rows, groups, counts).scan(unit, null);
            }
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    throw new IOException("Parse failure in " + diagnostic.getSource().getName()
                            + " at line " + diagnostic.getLineNumber());
                }
            }
            for (Row row : rows) {
                row.print(source, counts.getOrDefault(row.group(), 0) > 1);
            }
        }
    }

    private record Row(Path file, long start, long end, String name, int parameters, Metrics metrics, int group) {
        void print(String source, boolean duplicate) {
            String path = file.toString().replace("\"", "\"\"");
            System.out.printf(Locale.ROOT, "%s,\"%s\",%d,%d,%s,%d,%d,%d,%d,%d,%d,%s%n",
                    source, path, start, end, name, parameters, end - start + 1, metrics.decisions,
                    metrics.calls, metrics.emptyCatches, metrics.nullCollections, duplicate ? source + group : "");
        }
    }

    private static final class Inventory extends TreeScanner<Void, Void> {
        private final Path file;
        private final CompilationUnitTree unit;
        private final SourcePositions positions;
        private final List<Row> rows;
        private final Map<String, Integer> groups;
        private final Map<Integer, Integer> counts;

        Inventory(Path file, CompilationUnitTree unit, SourcePositions positions, List<Row> rows,
                Map<String, Integer> groups, Map<Integer, Integer> counts) {
            this.file = file;
            this.unit = unit;
            this.positions = positions;
            this.rows = rows;
            this.groups = groups;
            this.counts = counts;
        }

        @Override
        public Void visitMethod(MethodTree method, Void unused) {
            var metrics = new Metrics(String.valueOf(method.getReturnType()));
            var body = method.getBody();
            int group = 0;
            if (body != null) {
                metrics.scan(body, null);
                String text = body.toString();
                if (text.length() >= MIN_BODY_CHARS) {
                    group = groups.computeIfAbsent(text, ignored -> groups.size() + 1);
                    counts.merge(group, 1, Integer::sum);
                }
            }
            var lines = unit.getLineMap();
            rows.add(new Row(file, lines.getLineNumber(positions.getStartPosition(unit, method)),
                    lines.getLineNumber(positions.getEndPosition(unit, method) - 1), method.getName().toString(),
                    method.getParameters().size(), metrics, group));
            return super.visitMethod(method, unused);
        }
    }

    private static final class Metrics extends TreeScanner<Void, Void> {
        private final boolean collection;
        private int decisions;
        private int calls;
        private int emptyCatches;
        private int nullCollections;
        private int lambdaDepth;

        Metrics(String returnType) {
            int genericStart = returnType.indexOf('<');
            collection = genericStart >= 0 && COLLECTION.matcher(returnType.substring(0, genericStart + 1)).find();
        }

        @Override
        public Void scan(Tree tree, Void unused) {
            if (tree != null) {
                switch (tree.getKind()) {
                    case IF, WHILE_LOOP, DO_WHILE_LOOP, FOR_LOOP, ENHANCED_FOR_LOOP, CASE,
                            CONDITIONAL_EXPRESSION, CONDITIONAL_AND, CONDITIONAL_OR, CATCH -> decisions++;
                    case METHOD_INVOCATION -> calls++;
                    default -> { }
                }
            }
            return super.scan(tree, unused);
        }

        @Override
        public Void visitClass(ClassTree nested, Void unused) {
            // Nested classes have separate method entries.
            return null;
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
            lambdaDepth++;
            super.visitLambdaExpression(lambda, unused);
            lambdaDepth--;
            return null;
        }

        @Override
        public Void visitReturn(ReturnTree statement, Void unused) {
            var value = statement.getExpression();
            if (collection && lambdaDepth == 0 && value != null && value.getKind() == Tree.Kind.NULL_LITERAL) {
                nullCollections++;
            }
            return super.visitReturn(statement, unused);
        }

        @Override
        public Void visitCatch(CatchTree handler, Void unused) {
            if (handler.getBlock().getStatements().isEmpty()) {
                emptyCatches++;
            }
            return super.visitCatch(handler, unused);
        }
    }
}
