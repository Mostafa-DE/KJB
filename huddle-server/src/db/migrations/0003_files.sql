CREATE TABLE "file_recipients" (
	"file_id" text NOT NULL,
	"token_hash" text NOT NULL,
	"mailbox_hash" text NOT NULL,
	"acked_at" timestamp with time zone,
	CONSTRAINT "file_recipients_file_id_token_hash_pk" PRIMARY KEY("file_id","token_hash")
);
--> statement-breakpoint
CREATE TABLE "files" (
	"id" text PRIMARY KEY NOT NULL,
	"owner_hash" text NOT NULL,
	"size" integer NOT NULL,
	"parts" integer NOT NULL,
	"created_at" timestamp with time zone NOT NULL,
	"completed_at" timestamp with time zone,
	"expires_at" timestamp with time zone NOT NULL,
	CONSTRAINT "files_owner_hash_unique" UNIQUE("owner_hash")
);
--> statement-breakpoint
ALTER TABLE "file_recipients" ADD CONSTRAINT "file_recipients_file_id_files_id_fk" FOREIGN KEY ("file_id") REFERENCES "public"."files"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "files_expires_idx" ON "files" USING btree ("expires_at");