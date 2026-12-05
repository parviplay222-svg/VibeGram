/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.export.output;

import com.vibegram.messenger.export.ExportFormat;
import com.vibegram.messenger.export.ExportSettings;
import com.vibegram.messenger.export.api.ExportData;

import org.telegram.messenger.FileLog;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * "Text + media in a ZIP": every message goes to messages.txt as one readable line
 * ("[05.12.2026 12:30:15] Name: text"), media files (photos, round videos, voice messages…) stay in their
 * folders and are named next to the message. When the export finishes, the text and the media are packed into one
 * .zip in the export folder and the loose files are removed.
 */
public class TextZipWriter extends AbstractWriter {

    private static final String TEXT_FILE = "messages.txt";
    private static final String NL = "\r\n";

    private ExportSettings settings;
    private OutputFile output;
    private String dialogName = "chat";
    private String zipPath;
    private final HashMap<Long, String> names = new HashMap<>();

    @Override
    public Result start(ExportSettings settings, OutputFile.Stats stats) {
        this.settings = settings;
        output = new OutputFile(settings.path + TEXT_FILE, stats);
        return Result.SUCCESS;
    }

    @Override
    public Result writePersonal(ExportData.PersonalInfo data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeUserpicsStart(int count) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeUserpicsSlice(ArrayList<ExportData.Photo> data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeUserpicsEnd() {
        return Result.SUCCESS;
    }

    @Override
    public Result writeStoriesStart(int count) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeStoriesSlice(ExportData.StoriesSlice data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeStoriesEnd() {
        return Result.SUCCESS;
    }

    @Override
    public Result writeProfileMusicStart(int count) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeProfileMusicSlice(ArrayList<ExportData.Message> data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeProfileMusicEnd() {
        return Result.SUCCESS;
    }

    @Override
    public Result writeContactsList(ExportData.ContactsList data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeSessionsList(ExportData.SessionsList data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeOtherData(ExportData.File data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeDialogsStart(ExportData.DialogsInfo data) {
        return Result.SUCCESS;
    }

    @Override
    public Result writeDialogStart(ExportData.DialogInfo data) {
        String name = (data.name + (data.lastName.isEmpty() ? "" : " " + data.lastName)).trim();
        if (!name.isEmpty()) {
            dialogName = name;
        }
        String line = "==== " + (name.isEmpty() ? "Chat" : name) + " ====" + NL + NL;
        return output.writeBlock(line);
    }

    @Override
    public Result writeDialogSlice(ExportData.MessagesSlice data) {
        for (java.util.Map.Entry<Long, ExportData.Peer> entry : data.peers.entrySet()) {
            names.put(entry.getKey(), entry.getValue().name());
        }
        StringBuilder sb = new StringBuilder();
        for (ExportData.Message message : data.list) {
            sb.append('[').append(ExportFormat.dateTime(message.date)).append("] ");
            String from = names.get(message.fromId);
            if (from == null || from.isEmpty()) {
                from = message.signature != null && !message.signature.isEmpty() ? message.signature : "—";
            }
            sb.append(from).append(": ");
            if (message.forwarded) {
                sb.append("(переслано");
                if (message.forwardedFromName != null && !message.forwardedFromName.isEmpty()) {
                    sb.append(" от ").append(message.forwardedFromName);
                }
                sb.append(") ");
            }
            String media = mediaLine(message);
            String text = text(message);
            if (message.action != null && text.isEmpty() && media.isEmpty()) {
                text = "(служебное сообщение)";
            }
            sb.append(text);
            if (!media.isEmpty()) {
                if (!text.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(media);
            }
            if (message.edited != 0) {
                sb.append(" (изменено)");
            }
            sb.append(NL);
        }
        return output.writeBlock(sb.toString());
    }

    private static String text(ExportData.Message message) {
        StringBuilder sb = new StringBuilder();
        for (ExportData.TextPart part : message.text) {
            sb.append(part.text);
            if (part.type == ExportData.TextPart.Type.TextUrl && part.additional != null && !part.additional.isEmpty()) {
                sb.append(" (").append(part.additional).append(')');
            }
        }
        return sb.toString().replace("\r\n", "\n").replace("\n", NL + "    ");
    }

    private static String mediaLine(ExportData.Message message) {
        Object content = message.media != null ? message.media.content : null;
        if (content == null && message.actionPhoto == null) {
            return "";
        }
        String kind;
        if (content instanceof ExportData.Photo || message.actionPhoto != null) {
            kind = "Фото";
        } else if (content instanceof ExportData.Document document) {
            if (document.isVideoMessage) {
                kind = "Кружок";
            } else if (document.isVoiceMessage) {
                kind = "Голосовое";
            } else if (document.isSticker) {
                kind = "Стикер" + (document.stickerEmoji.isEmpty() ? "" : " " + document.stickerEmoji);
            } else if (document.isAnimated) {
                kind = "GIF";
            } else if (document.isVideoFile) {
                kind = "Видео";
            } else if (document.isAudioFile) {
                kind = "Аудио";
            } else {
                kind = "Файл" + (document.name.isEmpty() ? "" : " " + document.name);
            }
            if (document.duration > 0) {
                kind += ", " + ExportFormat.duration(document.duration);
            }
        } else if (content instanceof ExportData.SharedContact contact) {
            kind = "Контакт " + contact.info.name();
        } else if (content instanceof ExportData.GeoPoint point) {
            kind = String.format(Locale.US, "Геопозиция %.5f, %.5f", point.latitude, point.longitude);
        } else if (content instanceof ExportData.Venue) {
            kind = "Место";
        } else if (content instanceof ExportData.Poll) {
            kind = "Опрос";
        } else {
            kind = "Вложение";
        }
        ExportData.File file = message.file();
        String where;
        switch (file.skipReason) {
            case None -> where = file.relativePath.isEmpty() ? "" : file.relativePath;
            case FileSize -> where = "не скачано: больше лимита размера";
            case FileType -> where = "не скачано: тип не выбран в настройках экспорта";
            case Unavailable -> where = "недоступно";
            default -> where = "";
        }
        return "[" + kind + (where.isEmpty() ? "" : ": " + where) + "]";
    }

    @Override
    public Result writeDialogEnd() {
        return output.writeBlock(NL);
    }

    @Override
    public Result writeDialogsEnd() {
        return Result.SUCCESS;
    }

    @Override
    public Result finish() {
        File root = new File(settings.path);
        File zip = new File(root, safeName(dialogName) + ".zip");
        zipPath = zip.getAbsolutePath();
        ArrayList<File> files = new ArrayList<>();
        collect(root, files, zip);
        try (ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zip), 1 << 16))) {
            byte[] buffer = new byte[1 << 16];
            String rootPath = root.getCanonicalPath();
            for (File file : files) {
                String name = file.getCanonicalPath().substring(rootPath.length() + 1).replace(File.separatorChar, '/');
                ZipEntry entry = new ZipEntry(name);
                entry.setTime(file.lastModified());
                out.putNextEntry(entry);
                try (InputStream in = new BufferedInputStream(new FileInputStream(file), 1 << 16)) {
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                    }
                }
                out.closeEntry();
            }
        } catch (IOException e) {
            FileLog.e(e);
            zip.delete();
            zipPath = null;
            // the loose files are still there: the export is not lost
            return Result.SUCCESS;
        }
        for (File file : files) {
            file.delete();
        }
        deleteEmptyDirs(root);
        return Result.SUCCESS;
    }

    private static void collect(File dir, ArrayList<File> out, File skip) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, out, skip);
            } else if (!f.equals(skip)) {
                out.add(f);
            }
        }
    }

    private static void deleteEmptyDirs(File dir) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                deleteEmptyDirs(f);
                String[] left = f.list();
                if (left != null && left.length == 0) {
                    f.delete();
                }
            }
        }
    }

    private static String safeName(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (cleaned.length() > 60) {
            cleaned = cleaned.substring(0, 60).trim();
        }
        return cleaned.isEmpty() ? "chat" : cleaned;
    }

    @Override
    public String mainFilePath() {
        return zipPath != null ? zipPath : settings.path + TEXT_FILE;
    }
}
