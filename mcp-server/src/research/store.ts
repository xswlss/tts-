import fs from "node:fs";
import path from "node:path";
import { randomUUID } from "node:crypto";
import { jobIdSchema, type ResearchJob } from "./model.js";

/** Atomic whole-job checkpoints, with one writer process per directory. */
export class ResearchStore {
  constructor(private readonly directory: string) {
    fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
  }

  ids(): string[] {
    return fs.readdirSync(this.directory).flatMap(file => {
      const id = file.replace(/\.json$/, "");
      return file.endsWith(".json") && jobIdSchema.safeParse(id).success ? [id] : [];
    });
  }

  private filename(id: string): string {
    return path.join(this.directory, `${jobIdSchema.parse(id)}.json`);
  }

  read(id: string): ResearchJob | undefined {
    try {
      const job = JSON.parse(fs.readFileSync(this.filename(id), "utf8")) as ResearchJob;
      if (job?.id !== id || job.formatVersion !== 1) throw new Error("Unsupported research checkpoint");
      return job;
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === "ENOENT") return undefined;
      throw error;
    }
  }

  write(job: ResearchJob): void {
    const file = this.filename(job.id);
    const temp = `${file}.${randomUUID()}.tmp`;
    try {
      const fd = fs.openSync(temp, "wx", 0o600);
      try {
        fs.writeFileSync(fd, JSON.stringify(job));
        fs.fsyncSync(fd);
      } finally {
        fs.closeSync(fd);
      }
      fs.renameSync(temp, file);
      const parent = fs.openSync(this.directory, "r");
      try {
        fs.fsyncSync(parent);
      } finally {
        fs.closeSync(parent);
      }
    } finally {
      fs.rmSync(temp, { force: true });
    }
  }
}
