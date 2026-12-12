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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;

import org.apache.commons.lang3.SystemUtils;

/** Copies save content with the file metadata supported by the host platform. */
final class FileMetadata
{
	private FileMetadata()
	{
	}

	/**
	 * Copies to an unused staging path. macOS needs its system copy utility because the
	 * JDK's copy provider omits ACLs and exposes no ACL attribute view there.
	 */
	static void copy(Path source, Path destination) throws IOException
	{
		if (!SystemUtils.IS_OS_MAC)
		{
			Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES);
			return;
		}
		// Absolute arguments and no shell prevent filenames from becoming options or commands.
		Process process = new ProcessBuilder("/bin/cp", "-p", source.toAbsolutePath().toString(),
			destination.toAbsolutePath().toString()).redirectErrorStream(true)
			.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
		try
		{
			int result = process.waitFor();
			if (result != 0)
			{
				throw new IOException("Could not preserve macOS file metadata (copy exit code " + result + ")");
			}
			// cp -p preserves ACLs but does not retain the original birth time.
			Files.getFileAttributeView(destination, BasicFileAttributeView.class).setTimes(null, null,
				Files.readAttributes(source, BasicFileAttributes.class).creationTime());
		}
		catch (InterruptedException e)
		{
			process.destroyForcibly();
			// Do not remove the staging directory until its writer has stopped.
			process.onExit().join();
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while preserving file metadata", e);
		}
	}
}
