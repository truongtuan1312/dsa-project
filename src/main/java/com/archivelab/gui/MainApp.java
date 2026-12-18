package com.archivelab.gui;

import com.archivelab.archive.*;
import com.archivelab.util.FormatUtils;

import javax.swing.*;
import javax.swing.border.*;
import javax.swing.table.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.util.*;
import java.util.List;

public class MainApp extends JFrame {

    private final DefaultTableModel inputModel;
    private final DefaultTableModel archiveModel;
    private final List<File> inputFiles = new ArrayList<>();
    private final JComboBox<String> algorithmCombo;
    private final JTextArea logArea;
    private final JLabel statsLabel;
    private final JPanel ratioBarPanel;
    private final JPanel verificationPanel;
    private final JProgressBar overallProgress;
    private final JLabel overallRatioLabel;

    private File lastArchiveFile;

    public MainApp() {
        setTitle("Archive & Compression Lab — DSA Project");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1250, 780);
        setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(new EmptyBorder(10, 10, 10, 10));
        root.setBackground(new Color(245, 245, 245));

        root.add(buildHeader(), BorderLayout.NORTH);

        // Left panel: input files
        inputModel = new DefaultTableModel(new String[]{"File Name", "Size"}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        algorithmCombo = new JComboBox<>(new String[]{"Huffman", "LZ77", "RLE"});

        // Center panel: archive contents
        archiveModel = new DefaultTableModel(new String[]{"File Name", "Original", "Compressed", "Savings", "Method"}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };

        // Right panel: stats
        statsLabel = new JLabel("<html>No archive loaded</html>");
        overallProgress = new JProgressBar(0, 100);
        overallRatioLabel = new JLabel("Overall Ratio: —");
        verificationPanel = new JPanel();
        verificationPanel.setLayout(new BoxLayout(verificationPanel, BoxLayout.Y_AXIS));
        verificationPanel.setBackground(Color.WHITE);

        // Bottom: log
        logArea = new JTextArea(6, 80);

        // Ratio bars
        ratioBarPanel = new JPanel();
        ratioBarPanel.setLayout(new BoxLayout(ratioBarPanel, BoxLayout.Y_AXIS));
        ratioBarPanel.setBackground(Color.WHITE);

        JPanel leftPanel = buildInputPanel();
        JPanel centerPanel = buildArchivePanel();
        JPanel rightPanel = buildStatsPanel();
        JPanel bottomPanel = buildLogPanel();

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                leftPanel, centerPanel);
        mainSplit.setDividerLocation(340);
        mainSplit.setResizeWeight(0.3);

        JSplitPane outerSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                mainSplit, rightPanel);
        outerSplit.setDividerLocation(900);
        outerSplit.setResizeWeight(0.75);

        root.add(outerSplit, BorderLayout.CENTER);
        root.add(bottomPanel, BorderLayout.SOUTH);

        setContentPane(root);
    }

    private JPanel buildHeader() {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        header.setOpaque(false);

        JLabel title = new JLabel("ARCHIVE AND COMPRESSION LAB");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setForeground(new Color(44, 62, 80));

        JLabel subtitle = new JLabel("   INTERACTIVE DEMO — Huffman · LZ77 · RLE");
        subtitle.setFont(new Font("SansSerif", Font.PLAIN, 12));
        subtitle.setForeground(new Color(127, 140, 141));

        header.add(title);
        header.add(subtitle);
        return header;
    }

    private JPanel buildInputPanel() {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(new CompoundBorder(new TitledBorder("INPUT FILES"), new EmptyBorder(5, 5, 5, 5)));
        panel.setBackground(new Color(245, 245, 245));

        JTable inputTable = new JTable(inputModel);
        inputTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane scroll = new JScrollPane(inputTable);
        scroll.setPreferredSize(new Dimension(320, 200));

        JButton addBtn = styledButton("Add Files", new Color(52, 152, 219));
        addBtn.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setMultiSelectionEnabled(true);
            if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                for (File f : fc.getSelectedFiles()) {
                    inputFiles.add(f);
                    inputModel.addRow(new Object[]{f.getName(), FormatUtils.formatBytes(f.length())});
                }
                log("Added " + fc.getSelectedFiles().length + " file(s)");
            }
        });

        JButton removeBtn = styledButton("Remove", new Color(231, 76, 60));
        removeBtn.addActionListener(e -> {
            int sel = inputTable.getSelectedRow();
            if (sel >= 0) {
                String name = inputFiles.get(sel).getName();
                inputFiles.remove(sel);
                inputModel.removeRow(sel);
                log("Removed: " + name);
            }
        });

        JButton clearBtn = new JButton("Clear All");
        clearBtn.addActionListener(e -> {
            inputFiles.clear();
            inputModel.setRowCount(0);
            log("Cleared all input files");
        });

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        btnRow.setOpaque(false);
        btnRow.add(addBtn);
        btnRow.add(removeBtn);
        btnRow.add(clearBtn);

        JPanel algoPanel = new JPanel(new BorderLayout(4, 4));
        algoPanel.setOpaque(false);
        JLabel algoLabel = new JLabel("Compression Algorithm:");
        algoLabel.setFont(new Font("SansSerif", Font.BOLD, 11));
        algoPanel.add(algoLabel, BorderLayout.NORTH);
        algoPanel.add(algorithmCombo, BorderLayout.CENTER);

        JButton compressBtn = styledButton("Create Archive", new Color(39, 174, 96));
        compressBtn.setFont(new Font("SansSerif", Font.BOLD, 13));
        compressBtn.addActionListener(e -> createArchive());

        JButton compareBtn = styledButton("Compare All Algorithms", new Color(142, 68, 173));
        compareBtn.addActionListener(e -> compareAlgorithms());

        JPanel south = new JPanel();
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        south.setOpaque(false);
        south.add(btnRow);
        south.add(Box.createVerticalStrut(8));
        south.add(algoPanel);
        south.add(Box.createVerticalStrut(5));
        compressBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        compressBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 35));
        south.add(compressBtn);
        south.add(Box.createVerticalStrut(3));
        compareBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        compareBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        south.add(compareBtn);

        panel.add(scroll, BorderLayout.CENTER);
        panel.add(south, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildArchivePanel() {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(new CompoundBorder(new TitledBorder("ARCHIVE CONTENTS"), new EmptyBorder(5, 5, 5, 5)));
        panel.setBackground(new Color(245, 245, 245));

        JTable archiveTable = new JTable(archiveModel);
        archiveTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane scroll = new JScrollPane(archiveTable);

        JButton openBtn = styledButton("Open Archive", new Color(52, 152, 219));
        openBtn.addActionListener(e -> openArchive());

        JButton extractAllBtn = styledButton("Extract All", new Color(39, 174, 96));
        extractAllBtn.addActionListener(e -> extractAll());

        JButton extractOneBtn = styledButton("Extract Selected", new Color(243, 156, 18));
        extractOneBtn.addActionListener(e -> {
            int sel = archiveTable.getSelectedRow();
            if (sel >= 0) {
                extractSelected((String) archiveModel.getValueAt(sel, 0));
            } else {
                showWarning("Select a file from the archive table.");
            }
        });

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        btnRow.setOpaque(false);
        btnRow.add(openBtn);
        btnRow.add(extractAllBtn);
        btnRow.add(extractOneBtn);

        JScrollPane ratioScroll = new JScrollPane(ratioBarPanel);
        ratioScroll.setPreferredSize(new Dimension(400, 110));
        ratioScroll.setBorder(new TitledBorder("Compression Ratios"));

        JPanel south = new JPanel(new BorderLayout(4, 4));
        south.setOpaque(false);
        south.add(btnRow, BorderLayout.NORTH);
        south.add(ratioScroll, BorderLayout.CENTER);

        panel.add(scroll, BorderLayout.CENTER);
        panel.add(south, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildStatsPanel() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(new CompoundBorder(new TitledBorder("STATISTICS"), new EmptyBorder(5, 5, 5, 5)));
        panel.setBackground(new Color(245, 245, 245));
        panel.setPreferredSize(new Dimension(230, 400));

        overallRatioLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        overallRatioLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        overallProgress.setAlignmentX(Component.LEFT_ALIGNMENT);
        overallProgress.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        overallProgress.setStringPainted(true);

        statsLabel.setFont(new Font("SansSerif", Font.PLAIN, 11));
        statsLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JScrollPane verifyScroll = new JScrollPane(verificationPanel);
        verifyScroll.setBorder(new TitledBorder("INTEGRITY VERIFICATION"));
        verifyScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        verifyScroll.setPreferredSize(new Dimension(220, 200));

        panel.add(overallRatioLabel);
        panel.add(Box.createVerticalStrut(4));
        panel.add(overallProgress);
        panel.add(Box.createVerticalStrut(8));
        panel.add(statsLabel);
        panel.add(Box.createVerticalStrut(8));
        panel.add(verifyScroll);
        return panel;
    }

    private JPanel buildLogPanel() {
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.setBorder(new TitledBorder("LOG"));
        panel.setBackground(new Color(245, 245, 245));

        logArea.setEditable(false);
        logArea.setFont(new Font("Consolas", Font.PLAIN, 11));
        logArea.setBackground(new Color(44, 62, 80));
        logArea.setForeground(new Color(236, 240, 241));
        logArea.setCaretColor(Color.WHITE);

        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setPreferredSize(new Dimension(1000, 130));
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    private void createArchive() {
        if (inputFiles.isEmpty()) {
            showWarning("Please add files before creating an archive.");
            return;
        }

        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Save Archive As");
        fc.setSelectedFile(new File("archive.alab"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File outFile = fc.getSelectedFile();
        if (!outFile.getName().endsWith(".alab")) {
            outFile = new File(outFile.getAbsolutePath() + ".alab");
        }

        String method = (String) algorithmCombo.getSelectedItem();
        log("Creating archive with " + method + " compression...");

        File finalOut = outFile;
        new Thread(() -> {
            try {
                resetPeakHeap();
                ArchiveFormat.ArchiveResult result = ArchiveFormat.createArchive(
                        new ArrayList<>(inputFiles), finalOut, method);
                long memUsed = peakHeap();

                SwingUtilities.invokeLater(() -> {
                    populateArchiveTable(result.entries);
                    lastArchiveFile = finalOut;
                    updateRatioBars(result.entries);
                    updateStats(result, memUsed);
                    log(String.format("Archive created: %s | %d files | %s -> %s | %s | Time: %s | Peak heap: %s",
                            finalOut.getName(), result.entries.size(),
                            FormatUtils.formatBytes(result.totalOriginalSize),
                            FormatUtils.formatBytes(result.archiveSize),
                            FormatUtils.formatRatio(result.getOverallRatio()),
                            FormatUtils.formatNanos(result.elapsedNanos),
                            FormatUtils.formatBytes(memUsed)));
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    log("ERROR: " + ex.getMessage());
                    showWarning(ex.getMessage());
                });
            }
        }).start();
    }

    private void compareAlgorithms() {
        if (inputFiles.isEmpty()) {
            showWarning("Please add files before comparing.");
            return;
        }

        log("Comparing all compression algorithms...");
        new Thread(() -> {
            try {
                StringBuilder sb = new StringBuilder();
                sb.append(String.format("%-10s %-12s %-12s %-10s %-12s%n",
                        "Algorithm", "Original", "Compressed", "Ratio", "Time"));
                sb.append("-".repeat(58)).append("\n");

                List<byte[]> allData = new ArrayList<>();
                long totalOriginal = 0;
                for (File f : inputFiles) {
                    byte[] data = Files.readAllBytes(f.toPath());
                    allData.add(data);
                    totalOriginal += data.length;
                }

                for (String method : List.of("Huffman", "LZ77", "RLE")) {
                    var algo = ArchiveFormat.getAlgorithm(method);
                    long totalCompressed = 0;
                    long startNs = System.nanoTime();
                    for (byte[] data : allData) {
                        totalCompressed += algo.compress(data).length;
                    }
                    long elapsed = System.nanoTime() - startNs;
                    double ratio = totalOriginal == 0 ? 1.0 : (double) totalCompressed / totalOriginal;
                    final long to = totalOriginal;
                    sb.append(String.format("%-10s %-12s %-12s %-10s %-12s%n",
                            method,
                            FormatUtils.formatBytes(to),
                            FormatUtils.formatBytes(totalCompressed),
                            FormatUtils.formatRatio(ratio),
                            FormatUtils.formatNanos(elapsed)));
                }

                String report = sb.toString();
                SwingUtilities.invokeLater(() -> log("\n" + report));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> log("ERROR comparing: " + ex.getMessage()));
            }
        }).start();
    }

    private void openArchive() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Open Archive");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("ALAB Archive", "alab"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File file = fc.getSelectedFile();
        try {
            List<ArchiveEntry> entries = ArchiveFormat.listArchive(file);
            populateArchiveTable(entries);
            lastArchiveFile = file;
            updateRatioBars(entries);
            log("Opened archive: " + file.getName() + " (" + entries.size() + " files)");
        } catch (Exception ex) {
            log("ERROR: " + ex.getMessage());
            showWarning("Error opening archive: " + ex.getMessage());
        }
    }

    private void extractAll() {
        if (lastArchiveFile == null) {
            showWarning("Open or create an archive first.");
            return;
        }

        JFileChooser dc = new JFileChooser();
        dc.setDialogTitle("Select Output Directory");
        dc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (dc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File dir = dc.getSelectedFile();
        log("Extracting all files...");
        new Thread(() -> {
            try {
                ArchiveFormat.ExtractResult result = ArchiveFormat.extractAll(lastArchiveFile, dir);
                SwingUtilities.invokeLater(() -> {
                    showVerification(result);
                    log(String.format("Extracted %d files in %s",
                            result.files.size(), FormatUtils.formatNanos(result.elapsedNanos)));
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    log("ERROR: " + ex.getMessage());
                    showWarning(ex.getMessage());
                });
            }
        }).start();
    }

    private void extractSelected(String fileName) {
        if (lastArchiveFile == null) {
            showWarning("Open or create an archive first.");
            return;
        }

        JFileChooser dc = new JFileChooser();
        dc.setDialogTitle("Select Output Directory");
        dc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (dc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File dir = dc.getSelectedFile();
        log("Extracting: " + fileName);
        new Thread(() -> {
            try {
                ArchiveFormat.ExtractResult result = ArchiveFormat.extractSingle(lastArchiveFile, dir, fileName);
                SwingUtilities.invokeLater(() -> {
                    showVerification(result);
                    log(String.format("Extracted '%s' in %s",
                            fileName, FormatUtils.formatNanos(result.elapsedNanos)));
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    log("ERROR: " + ex.getMessage());
                    showWarning(ex.getMessage());
                });
            }
        }).start();
    }

    private void populateArchiveTable(List<ArchiveEntry> entries) {
        archiveModel.setRowCount(0);
        for (ArchiveEntry e : entries) {
            archiveModel.addRow(new Object[]{
                    e.getFileName(),
                    FormatUtils.formatBytes(e.getOriginalSize()),
                    FormatUtils.formatBytes(e.getCompressedSize()),
                    e.getCompressionPercentage(),
                    e.getCompressionMethod()
            });
        }
    }

    private void updateRatioBars(List<ArchiveEntry> entries) {
        ratioBarPanel.removeAll();
        for (ArchiveEntry entry : entries) {
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
            row.setOpaque(false);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));

            JLabel name = new JLabel(entry.getFileName());
            name.setPreferredSize(new Dimension(120, 16));
            name.setFont(new Font("SansSerif", Font.PLAIN, 10));

            double ratio = entry.getCompressionRatio();
            JProgressBar bar = new JProgressBar(0, 200);
            bar.setValue((int) (Math.min(ratio, 2.0) * 100));
            bar.setPreferredSize(new Dimension(200, 16));
            bar.setStringPainted(true);
            bar.setString(entry.getCompressionPercentage());

            if (ratio <= 0.5) bar.setForeground(new Color(39, 174, 96));
            else if (ratio <= 0.8) bar.setForeground(new Color(243, 156, 18));
            else if (ratio <= 1.0) bar.setForeground(new Color(230, 126, 34));
            else bar.setForeground(new Color(231, 76, 60));

            row.add(name);
            row.add(bar);
            ratioBarPanel.add(row);
        }
        ratioBarPanel.revalidate();
        ratioBarPanel.repaint();
    }

    private void updateStats(ArchiveFormat.ArchiveResult result, long memUsed) {
        double ratio = result.getOverallRatio();
        overallProgress.setValue((int) (Math.min(ratio, 1.0) * 100));
        overallProgress.setString(String.format("%.1f%%", ratio * 100));
        overallRatioLabel.setText("Overall: " + FormatUtils.formatRatio(ratio));

        statsLabel.setText(String.format(
                "<html>Files: %d<br>Original: %s<br>Archive: %s<br>Time: %s<br>Peak heap: %s</html>",
                result.entries.size(),
                FormatUtils.formatBytes(result.totalOriginalSize),
                FormatUtils.formatBytes(result.archiveSize),
                FormatUtils.formatNanos(result.elapsedNanos),
                FormatUtils.formatBytes(memUsed)));
    }

    private void showVerification(ArchiveFormat.ExtractResult result) {
        verificationPanel.removeAll();
        for (ArchiveFormat.ExtractedFile f : result.files) {
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
            row.setOpaque(false);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));

            JLabel icon = new JLabel(f.integrityOk ? "✔" : "✘");
            icon.setForeground(f.integrityOk ? new Color(39, 174, 96) : new Color(231, 76, 60));
            icon.setFont(new Font("SansSerif", Font.BOLD, 14));

            JLabel nameLabel = new JLabel(f.fileName);
            nameLabel.setFont(new Font("SansSerif", Font.PLAIN, 11));

            JLabel status = new JLabel(f.integrityOk ? "SHA-256 MATCH" : "MISMATCH");
            status.setForeground(f.integrityOk ? new Color(39, 174, 96) : new Color(231, 76, 60));
            status.setFont(new Font("SansSerif", Font.BOLD, 10));

            JLabel size = new JLabel(FormatUtils.formatBytes(f.size));
            size.setFont(new Font("SansSerif", Font.PLAIN, 10));

            row.add(icon);
            row.add(nameLabel);
            row.add(status);
            row.add(size);
            verificationPanel.add(row);
        }

        JLabel timeLabel = new JLabel("Extraction time: " + FormatUtils.formatNanos(result.elapsedNanos));
        timeLabel.setFont(new Font("SansSerif", Font.BOLD, 10));
        JPanel timeRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        timeRow.setOpaque(false);
        timeRow.add(timeLabel);
        verificationPanel.add(timeRow);

        verificationPanel.revalidate();
        verificationPanel.repaint();
    }

    private void log(String message) {
        String timestamp = java.time.LocalTime.now().format(
                java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
        SwingUtilities.invokeLater(() -> {
            logArea.append("[" + timestamp + "] " + message + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    // Peak heap usage as recorded by the JVM's memory pools since the last reset.
    private static void resetPeakHeap() {
        System.gc();
        ManagementFactory.getMemoryPoolMXBeans().forEach(MemoryPoolMXBean::resetPeakUsage);
    }

    private static long peakHeap() {
        return ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(p -> p.getType() == MemoryType.HEAP)
                .mapToLong(p -> p.getPeakUsage().getUsed())
                .sum();
    }

    private void showWarning(String message) {
        JOptionPane.showMessageDialog(this, message, "Warning", JOptionPane.WARNING_MESSAGE);
    }

    private static JButton styledButton(String text, Color bg) {
        JButton btn = new JButton(text);
        btn.setBackground(bg);
        btn.setForeground(Color.WHITE);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setOpaque(true);
        return btn;
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {}

        SwingUtilities.invokeLater(() -> new MainApp().setVisible(true));
    }
}
