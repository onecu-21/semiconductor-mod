// A smiley bouncing around a 256x256 panel (8x8 displays).
//
// Sending all 65536 pixels after every move would take most of a tick, so right
// after a step only the box around the face is redrawn (38x34 = 1292 cycles).
// The rest of the time the whole screen is scanned in the background, which
// repaints a panel that was joined later. Two stages keep the logic shallow,
// which is what sets the clock speed.
//
// screen = {we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}
module bounce(input clk, output [40:0] screen);
    reg [14:0] slow = 0;            // one step every 32768 cycles
    reg [7:0] px = 0, py = 40;      // top left of the 36x32 face
    reg left = 0, up = 0;
    reg [2:0] color = 0;

    reg boxing = 0;                 // redrawing the box around the face
    reg [5:0] bx = 0, by = 0;
    reg [15:0] scan = 0;            // background refresh: {y, x}

    wire step = &slow;
    wire hit_x = left ? px == 0 : px == 8'd220;
    wire hit_y = up ? py == 0 : py == 8'd224;
    wire next_left = left ^ hit_x, next_up = up ^ hit_y;

    always @(posedge clk) begin
        slow <= slow + 15'd1;
        if (step) begin
            left <= next_left;
            up <= next_up;
            px <= next_left ? px - 8'd1 : px + 8'd1;
            py <= next_up ? py - 8'd1 : py + 8'd1;
            if (hit_x || hit_y) color <= color + 3'd1;
            boxing <= 1;
            bx <= 0;
            by <= 0;
        end else if (boxing) begin
            if (bx == 6'd37) begin
                bx <= 0;
                by <= by + 6'd1;
                if (by == 6'd33) boxing <= 0;
            end else
                bx <= bx + 6'd1;
        end else
            scan <= scan + 16'd1;
    end

    // Stage 1: which pixel.
    wire [8:0] box_x = {1'b0, px} + {3'd0, bx} - 9'd1;
    wire [8:0] box_y = {1'b0, py} + {3'd0, by} - 9'd1;
    reg we = 0;
    reg [7:0] x = 0, y = 0;
    always @(posedge clk) begin
        we <= boxing ? !box_x[8] && !box_y[8] : 1'b1;
        x <= boxing ? box_x[7:0] : scan[7:0];
        y <= boxing ? box_y[7:0] : scan[15:8];
    end

    // Stage 2: its color. The face is a 9x8 picture, four times as large.
    wire [7:0] dx = x - px, dy = y - py;
    reg [8:0] row;
    always @* case (dy[4:2])
        3'd0: row = 9'b001111100;
        3'd1: row = 9'b011111110;
        3'd2: row = 9'b110111011;   // eyes
        3'd3: row = 9'b111111111;
        3'd4: row = 9'b101111101;
        3'd5: row = 9'b110000011;   // smile
        3'd6: row = 9'b011111110;
        3'd7: row = 9'b001111100;
    endcase
    wire inside = x >= px && dx < 8'd36 && y >= py && dy < 8'd32;
    wire face = inside && row[dx[5:2]];

    reg [23:0] tint;
    always @* case (color)
        3'd0: tint = 24'hffe000;
        3'd1: tint = 24'hff3030;
        3'd2: tint = 24'h30ff60;
        3'd3: tint = 24'h30a0ff;
        3'd4: tint = 24'hff40e0;
        3'd5: tint = 24'h40ffff;
        3'd6: tint = 24'hff9020;
        3'd7: tint = 24'hffffff;
    endcase

    assign screen = {we, y, x, face ? tint : 24'h080818};
endmodule
