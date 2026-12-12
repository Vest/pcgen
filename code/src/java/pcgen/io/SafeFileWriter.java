/*
 * Copyright 2026 Vest <Vest@users.noreply.github.com>
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA
 */
package pcgen.io;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;

/**
 * Saves files so that a failure or crash never leaves a partly written or missing file:
 * the content goes to a temporary file in the same folder, which then replaces the target.
 */
public final class SafeFileWriter
{
	private static final String BACKUP_SUFFIX = ".bak"; //$NON-NLS-1$

	/** Supplies the content of a file being saved. */
	@FunctionalInterface
	public interface Content
	{
		/**
		 * Writes the complete file content.
		 *
		 * @param writer the UTF-8 writer for the new file
		 * @throws IOException if the content cannot be written; the target is then left unchanged
		 */
		void writeTo(Writer writer) throws IOException;
	}

	private SafeFileWriter()
	{
	}

	/** Creates a required backup immediately before the saved file is replaced. */
	@FunctionalInterface
	public interface Backup
	{
		/** @throws IOException if the backup cannot be created and the save must abort */
		void create() throws IOException;
	}

	/**
	 * Replaces {@code target} with the given UTF-8 content. Until the final rename the target keeps
	 * its old content; on failure the temporary file is removed and the target is untouched. An
	 * existing target's POSIX permissions are kept.
	 *
	 * @param target  the file to create or replace
	 * @param content writes the new content
	 * @throws IOException if the content cannot be written or the target cannot be replaced
	 */
	public static void write(Path target, Content content) throws IOException
	{
		write(target, content, null);
	}

	/**
	 * Serializes staging, backup, and replacement within this JVM. A backup is attempted only
	 * after the new content has been written successfully; other processes need their own coordination.
	 *
	 * @param target the file to create or replace
	 * @param content supplies the complete new content
	 * @param backup the backup operation, or {@code null} when no backup is requested
	 * @throws IOException if staging, backup, or replacement fails
	 */
	public static synchronized void write(Path target, Content content, Backup backup) throws IOException
	{
		Path absoluteTarget = resolveTarget(target);
		try (TemporarySaveFile stage = TemporarySaveFile.create(absoluteTarget.getParent()))
		{
			Path temp = stage.file();
			prepareReplacement(absoluteTarget, temp);
			try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
				Writer writer = new BufferedWriter(Channels.newWriter(channel, StandardCharsets.UTF_8)))
			{
				content.writeTo(writer);
				writer.flush();
				channel.force(true);
			}
			if (backup != null)
			{
				backup.create();
			}
			replace(temp, absoluteTarget);
			stage.committed();
		}
	}

	/** Resolves existing symlinks; dangling links fail instead of being replaced by regular files. */
	private static Path resolveTarget(Path target) throws IOException
	{
		Path absolute = target.toAbsolutePath();
		try
		{
			return absolute.toRealPath();
		}
		catch (NoSuchFileException e)
		{
			if (Files.isSymbolicLink(absolute))
			{
				throw e;
			}
			return absolute.getParent().toRealPath().resolve(absolute.getFileName());
		}
	}

	/**
	 * Copies {@code file} to {@code backupDir} as {@code <name>.bak}, replacing an older backup.
	 * The file itself is not moved, so it stays in place if the backup fails.
	 *
	 * @param file      the file to back up
	 * @param backupDir the folder for the backup; created if missing
	 * @return the backup file
	 * @throws IOException if the backup cannot be written
	 */
	public static synchronized Path backup(Path file, Path backupDir) throws IOException
	{
		Files.createDirectories(backupDir);
		Path backup = backupDir.resolve(file.getFileName().toString() + BACKUP_SUFFIX).toAbsolutePath();
		try (TemporarySaveFile stage = TemporarySaveFile.create(backup.getParent()))
		{
			FileMetadata.copy(file, stage.file());
			replace(stage.file(), backup);
			stage.committed();
		}
		return backup;
	}

	/** Stages the original attributes before writing, retaining ACLs and extended attributes the provider can copy. */
	private static void prepareReplacement(Path from, Path to) throws IOException
	{
		if (!Files.exists(from))
		{
			Files.createFile(to);
			return;
		}
		if (!Files.isRegularFile(from) || !Files.isWritable(from))
		{
			throw new AccessDeniedException(from.toString(), null, "The save target must be a writable regular file");
		}
		if (from.getFileSystem().supportedFileAttributeViews().contains("unix")
			&& ((Number) Files.getAttribute(from, "unix:nlink")).intValue() > 1)
		{
			throw new IOException("The save target has multiple hard links; save to a new file to avoid breaking them");
		}
		FileMetadata.copy(from, to);

	}

	private static void replace(Path temp, Path target) throws IOException
	{
		Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}
}
